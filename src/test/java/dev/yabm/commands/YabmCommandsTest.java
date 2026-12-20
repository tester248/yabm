package dev.yabm.commands;

import com.mojang.brigadier.CommandDispatcher;
import dev.yabm.backup.ArchiveResult;
import dev.yabm.backup.Archiver;
import dev.yabm.backup.CloudTarget;
import dev.yabm.backup.SaveCoordinator;
import dev.yabm.cloud.GraphResponse;
import dev.yabm.cloud.GraphTransport;
import dev.yabm.cloud.TokenPair;
import dev.yabm.cloud.TokenStore;
import dev.yabm.config.ConfigManager;
import dev.yabm.config.YabmConfig;
import dev.yabm.runtime.YabmRuntime;
import dev.yabm.sched.ServerProbe;
import dev.yabm.state.BackupJournal;
import dev.yabm.state.PendingBackup;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class YabmCommandsTest {

    @BeforeAll
    static void bootstrapMinecraft() {
        net.minecraft.SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @TempDir
    Path tmp;

    Path serverRoot;
    Path configPath;
    Path tokenPath;
    Path journalPath;
    Path lastRunPath;

    ConfigManager configManager;
    FakeTransport transport;
    FakeCloud cloud;
    RecordingArchiver archiver;
    RecordingSaveCoordinator saveCoordinator;
    MutableProbe probe;
    List<String> notifications;
    TokenStore tokenStore;
    YabmRuntime runtime;

    @BeforeEach
    void setUp() {
        serverRoot = tmp;
        configPath = tmp.resolve("config/yabm.json");
        tokenPath = tmp.resolve("config/onedrive-token.json");
        journalPath = tmp.resolve("config/yabm-state.json");
        lastRunPath = tmp.resolve("config/yabm-last-run");

        configManager = new ConfigManager();
        configManager.save(configPath, config(60, true, true));

        transport = new FakeTransport();
        cloud = new FakeCloud();
        archiver = new RecordingArchiver();
        saveCoordinator = new RecordingSaveCoordinator();
        probe = new MutableProbe();
        notifications = new ArrayList<>();

        tokenStore = new TokenStore();
        tokenStore.save(tokenPath, new TokenPair("access", "refresh", Long.MAX_VALUE));

        runtime = newRuntime();
    }

    private YabmRuntime newRuntime() {
        return new YabmRuntime(serverRoot, configPath, configManager, transport, cloud,
                archiver, saveCoordinator, probe, notifications::add,
                Runnable::run, Runnable::run);
    }

    private YabmConfig config(int interval, boolean playersOnly, boolean deleteLocal) {
        return new YabmConfig(interval, playersOnly, Path.of("backups"),
                List.of("backups", "logs"), true, deleteLocal, 3, 6, "client-id", "approot", "", "",
                false, "yabm-", "epoch", "");
    }

    @Test
    void registersCommandTree() {
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        YabmCommands.register(dispatcher, runtime);

        var root = dispatcher.getRoot().getChild("yabm");
        assertNotNull(root);
        assertNotNull(root.getCommand(), "bare /yabm should show help");
        Set<String> children = root.getChildren().stream()
                .map(node -> node.getName())
                .collect(Collectors.toSet());
        assertTrue(children.containsAll(List.of("help", "link", "unlink", "backup", "status", "reload")),
                "unexpected children: " + children);
        for (String sub : List.of("help", "link", "unlink", "backup", "status", "reload")) {
            assertTrue(YabmCommands.helpText().contains("/yabm " + sub),
                    "help text must list /yabm " + sub + ": " + YabmCommands.helpText());
        }
    }

    @Test
    void linkReportsDeviceCodeAndStoresToken() {
        List<String> out = new ArrayList<>();

        String immediate = runtime.link(out::add);

        assertNotNull(immediate);
        assertTrue(out.stream().anyMatch(m -> m.contains("https://microsoft.com/devicelogin")),
                "device code messages: " + out);
        assertTrue(out.stream().anyMatch(m -> m.contains("ABCD-1234")), "device code messages: " + out);
        assertTrue(Files.exists(tokenPath));
        assertEquals("fresh-access", tokenStore.load(tokenPath).orElseThrow().accessToken());
    }

    @Test
    void unlinkRemovesTokenFile() {
        assertTrue(Files.exists(tokenPath));
        runtime.unlink();
        assertFalse(Files.exists(tokenPath));
    }

    @Test
    void statusShowsNextRunAndPending() throws Exception {
        Files.createDirectories(tmp.resolve("backups"));
        Path pendingZip = Files.write(tmp.resolve("backups/yabm-1.zip"), new byte[]{1, 2, 3});
        new BackupJournal().save(journalPath,
                List.of(new PendingBackup(pendingZip, "yabm-1.zip", 1)));

        List<String> out = new ArrayList<>();
        String status = runtime.status();

        assertTrue(status.contains("pending uploads: 1"), status);
        assertTrue(status.contains("next run"), status);
        assertTrue(status.contains("interval: 60m"), status);
        assertTrue(status.contains("remote backups: 0"), status);
        assertTrue(status.contains("target: approot/"), status);
    }

    @Test
    void backupNowRespectsGateUnlessForced() {
        probe.players = 0;
        List<String> out = new ArrayList<>();

        String denied = runtime.backupNow(false, out::add);
        assertTrue(denied.toLowerCase().contains("players"), denied);
        assertEquals(0, archiver.calls);

        String started = runtime.backupNow(true, out::add);
        assertNotNull(started);
        assertEquals(1, archiver.calls);
        assertEquals(1, cloud.uploaded.size());
        assertEquals(1, saveCoordinator.freezes);
        assertEquals(1, saveCoordinator.resumes);
    }

    @Test
    void scheduledRunWaitsForPlayersThenPersistsLastRun() {
        probe.now = 10_000_000L;
        probe.players = 0;
        runtime.tick();
        assertEquals(0, archiver.calls, "gate must block scheduling");

        probe.players = 1;
        runtime.tick();
        assertEquals(1, archiver.calls, "due run should fire once a player is online");
        assertTrue(Files.exists(lastRunPath), "last run timestamp should persist");

        runtime.tick();
        assertEquals(1, archiver.calls, "interval should now be reset");
    }

    @Test
    void startupRetriesLivePendingBeforeNewBackup() throws Exception {
        Files.createDirectories(tmp.resolve("backups"));
        Path pendingZip = Files.write(tmp.resolve("backups/yabm-2.zip"), new byte[]{4, 5, 6});
        new BackupJournal().save(journalPath,
                List.of(new PendingBackup(pendingZip, "yabm-2.zip", 0)));
        probe.players = 0;

        runtime.onServerStarted();

        assertEquals(List.of("yabm-2.zip"), cloud.uploaded);
        assertEquals(0, archiver.calls, "pending retry must not create a new archive");
        assertTrue(new BackupJournal().load(journalPath).isEmpty());
    }

    @Test
    void startupHintWhenUnlinkedAndUploadEnabled() throws Exception {
        Files.delete(tokenPath);
        String hint = runtime.oneDriveStartupHint();
        assertNotNull(hint);
        assertTrue(hint.contains("/yabm link"), hint);
    }

    @Test
    void startupHintWhenClientIdMissing() throws Exception {
        configManager.save(configPath, new YabmConfig(60, true, Path.of("backups"),
                List.of("backups", "logs"), true, true, 3, 6, "", "approot", "", "",
                false, "yabm-", "epoch", ""));
        runtime = newRuntime(); // reload config with blank client id
        String hint = runtime.oneDriveStartupHint();
        assertNotNull(hint);
        assertTrue(hint.contains("onedriveClientId"), hint);
    }

    @Test
    void noStartupHintWhenUploadDisabled() throws Exception {
        configManager.save(configPath, new YabmConfig(60, true, Path.of("backups"),
                List.of("backups", "logs"), false, true, 3, 6, "", "approot", "", "",
                false, "yabm-", "epoch", ""));
        runtime = newRuntime();
        assertNull(runtime.oneDriveStartupHint());
    }

    @Test
    void verboseChatSuppressedUnlessDebugMode() {
        assertFalse(runtime.shouldBroadcast("Archive created: x.zip (1 MB, 2 entries)"));
        assertFalse(runtime.shouldBroadcast("Backup complete: x.zip"));
        assertFalse(runtime.shouldBroadcast("Pruned remote backup x.zip"));
        assertFalse(runtime.shouldBroadcast("Backup started: saving..."));
        assertTrue(runtime.shouldBroadcast("Upload failed for x.zip; kept locally"));
        assertTrue(runtime.shouldBroadcast("OneDrive link failed: HTTP 400"));

        // With debugMode on, everything is broadcast.
        configManager.save(configPath, new YabmConfig(60, true, Path.of("backups"),
                List.of("backups", "logs"), true, true, 3, 6, "client-id", "approot", "", "",
                true, "yabm-", "epoch", ""));
        runtime = newRuntime();
        assertTrue(runtime.shouldBroadcast("Archive created: x.zip"));
        assertTrue(runtime.shouldBroadcast("Backup complete: x.zip"));
    }

    @Test
    void reloadAppliesNewInterval() {
        configManager.save(configPath, config(30, true, true));
        String message = runtime.reload();
        assertTrue(message.contains("30"), message);
        assertEquals(30, runtime.config().intervalMinutes());
    }

    static class MutableProbe implements ServerProbe {
        boolean running = true;
        int players;
        long now = 1_000_000L;

        @Override
        public boolean isServerRunning() {
            return running;
        }

        @Override
        public int playerCount() {
            return players;
        }

        @Override
        public long epochMillis() {
            return now;
        }
    }

    static class FakeCloud implements CloudTarget {
        final List<String> remote = new ArrayList<>();
        final List<String> uploaded = new ArrayList<>();

        @Override
        public boolean upload(Path localFile, String remoteName) {
            if (!Files.exists(localFile)) {
                return false;
            }
            uploaded.add(remoteName);
            if (!remote.contains(remoteName)) {
                remote.add(remoteName);
            }
            return true;
        }

        @Override
        public void deleteRemote(String remoteName) {
            remote.remove(remoteName);
        }

        @Override
        public List<String> listRemoteNames() {
            return new ArrayList<>(remote);
        }
    }

    static class RecordingArchiver implements Archiver {
        int calls;

        @Override
        public ArchiveResult archive(Path root, Path outputDir, YabmConfig cfg) {
            calls++;
            try {
                Path dir = root.resolve(cfg.backupDirectory());
                Files.createDirectories(dir);
                Path zip = dir.resolve("yabm-" + calls + ".zip");
                Files.write(zip, new byte[]{1, 2, 3});
                return new ArchiveResult(zip, 1, 3);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }
    }

    static class RecordingSaveCoordinator implements SaveCoordinator {
        int freezes;
        int resumes;

        @Override
        public void freezeWrites() {
            freezes++;
        }

        @Override
        public void resumeWrites() {
            resumes++;
        }
    }

    static class FakeTransport implements GraphTransport {
        @Override
        public GraphResponse post(String url, String body, Map<String, String> headers) {
            if (url.contains("devicecode")) {
                return new GraphResponse(200, """
                        {"device_code":"dc","user_code":"ABCD-1234",
                         "verification_uri":"https://microsoft.com/devicelogin",
                         "expires_in":900,"interval":0}
                        """);
            }
            if (url.contains("/token")) {
                return new GraphResponse(200, """
                        {"access_token":"fresh-access","refresh_token":"fresh-refresh","expires_in":3600}
                        """);
            }
            return new GraphResponse(200, "{}");
        }

        @Override
        public GraphResponse put(String url, byte[] body, Map<String, String> headers) {
            return new GraphResponse(200, "{}");
        }

        @Override
        public GraphResponse get(String url, Map<String, String> headers) {
            return new GraphResponse(200, "{\"value\":[]}");
        }

        @Override
        public GraphResponse delete(String url, Map<String, String> headers) {
            return new GraphResponse(204, "");
        }
    }
}
