package dev.yabm.runtime;

import dev.yabm.backup.Archiver;
import dev.yabm.backup.BackupRunner;
import dev.yabm.backup.CloudTarget;
import dev.yabm.backup.SaveCoordinator;
import dev.yabm.cloud.GraphTransport;
import dev.yabm.cloud.OAuthDeviceFlow;
import dev.yabm.cloud.TokenPair;
import dev.yabm.cloud.TokenStore;
import dev.yabm.config.ConfigManager;
import dev.yabm.config.YabmConfig;
import dev.yabm.sched.BackupScheduler;
import dev.yabm.sched.ServerProbe;
import dev.yabm.state.BackupJournal;
import dev.yabm.state.PendingBackup;
import dev.yabm.state.RetryPolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/**
 * Composition root and command backend. Owns the mutable config, scheduler,
 * runner, token store and journal; performs all backup work off the server
 * thread. Pure of Minecraft types so it can be unit tested.
 *
 * <p>Threading: {@link #tick()} and the command methods are called from the
 * server thread. {@code backupExecutor} runs backup cycles sequentially;
 * {@code backgroundTasks} runs short auxiliary work (device-code polling,
 * remote listing) without blocking either.
 */
public class YabmRuntime {

    private static final Logger LOGGER = LoggerFactory.getLogger("yabm");
    private static final long PENDING_RETRY_DELAY_MS = 10 * 60_000L;

    /** Messages that are only broadcast to chat when debugMode is enabled. */
    private static final List<String> VERBOSE_PREFIXES = List.of(
            "Backup started",
            "Archive created:",
            "Backup complete:",
            "Pruned remote backup",
            "Uploaded pending backup",
            "OneDrive linked");

    private final Path serverRoot;
    private final Path configPath;
    private final Path tokenPath;
    private final Path journalPath;
    private final Path lastRunPath;
    private final ConfigManager configManager;
    private final GraphTransport transport;
    private final CloudTarget cloud;
    private final Archiver archiver;
    private final SaveCoordinator saveCoordinator;
    private final ServerProbe probe;
    private final Consumer<String> notify;
    private final Executor backupExecutor;
    private final Consumer<Runnable> backgroundTasks;
    private final TokenStore tokenStore;
    private final OAuthDeviceFlow oauth;
    private final BackupJournal journal;
    private final RetryPolicy retryPolicy = new RetryPolicy();

    private volatile YabmConfig config;
    private volatile BackupScheduler scheduler;
    private volatile BackupRunner runner;
    private volatile boolean backupRunning;
    private volatile long pendingRetryAt;
    private volatile int remoteCount = -1;
    private volatile boolean linkInProgress;
    private volatile String pendingLinkMessage;

    public YabmRuntime(Path serverRoot, Path configPath, ConfigManager configManager,
                       GraphTransport transport, CloudTarget cloud, Archiver archiver,
                       SaveCoordinator saveCoordinator, ServerProbe probe,
                       Consumer<String> notify, Executor backupExecutor,
                       Consumer<Runnable> backgroundTasks) {
        this.serverRoot = serverRoot.toAbsolutePath().normalize();
        this.configPath = configPath.toAbsolutePath().normalize();
        this.tokenPath = this.configPath.resolveSibling("onedrive-token.json");
        this.journalPath = this.configPath.resolveSibling("yabm-state.json");
        this.lastRunPath = this.configPath.resolveSibling("yabm-last-run");
        this.configManager = configManager;
        this.transport = transport;
        this.cloud = cloud;
        this.archiver = archiver;
        this.saveCoordinator = saveCoordinator;
        this.probe = probe;
        this.notify = notify;
        this.backupExecutor = backupExecutor;
        this.backgroundTasks = backgroundTasks;
        this.tokenStore = new TokenStore();
        this.oauth = new OAuthDeviceFlow();
        this.journal = new BackupJournal();

        boolean created = !Files.isRegularFile(this.configPath);
        this.config = configManager.load(this.configPath);
        if (created) {
            configManager.writeDefaultConfig(this.configPath);
        }
        this.scheduler = new BackupScheduler(this.config, probe, loadLastRunAt());
        rebuildRunner();
    }

    public YabmConfig config() {
        return config;
    }

    /** Whether a message should reach players in chat (respects debugMode). */
    public boolean shouldBroadcast(String message) {
        if (config.debugMode()) {
            return true;
        }
        for (String prefix : VERBOSE_PREFIXES) {
            if (message.startsWith(prefix)) {
                return false;
            }
        }
        return true;
    }

    /** Called once after the server is started. */
    public synchronized void onServerStarted() {
        scheduler.onServerStart();
        if (hasLivePending()) {
            LOGGER.info("Pending uploads found at startup; retrying before new backups");
            submitBackup(false, msg -> {
            });
        }
    }

    /** Called every server tick. */
    public synchronized void tick() {
        if (backupRunning) {
            return;
        }
        long now = probe.epochMillis();
        if (pendingRetryAt > 0 && now >= pendingRetryAt) {
            pendingRetryAt = 0;
            submitBackup(false, msg -> {
            });
            return;
        }
        if (scheduler.shouldRunNow()) {
            scheduler.markRunExecuted();
            submitBackup(true, msg -> {
            });
        }
    }

    /** Starts the device-code flow; the code is delivered asynchronously. */
    public synchronized String link(Consumer<String> out) {
        String clientId = config.onedriveClientId();
        if (clientId == null || clientId.isBlank()) {
            return "Set onedriveClientId in config/yabm.json first (see README).";
        }
        if (linkInProgress) {
            String pending = pendingLinkMessage;
            return pending != null ? pending
                    : "OneDrive sign-in is already in progress; the code will appear in the console shortly.";
        }
        linkInProgress = true;
        String scope = OAuthDeviceFlow.scopeFor(config.onedriveStorage());
        String target = config.onedriveStorage() + "/" + config.onedriveFolder();
        backgroundTasks.accept(() -> {
            try {
                OAuthDeviceFlow.DeviceCodeSession session =
                        oauth.startDeviceCode(clientId, transport, scope);
                String message = "To link OneDrive, open " + session.verificationUri()
                        + " and enter code " + session.userCode();
                pendingLinkMessage = message;
                // Log directly: chat output is queued on the server thread and
                // would stall while the server is paused (no players online).
                LOGGER.info("OneDrive link: {}", message);
                out.accept(message);
                TokenPair token = oauth.pollForToken(clientId, session, transport);
                tokenStore.save(tokenPath, token);
                LOGGER.info("OneDrive account linked (target {})", target);
                out.accept("OneDrive linked; token saved. Target: " + target);
            } catch (Exception e) {
                LOGGER.warn("OneDrive link failed: {}", e.getMessage());
                out.accept("OneDrive link failed: " + e.getMessage());
            } finally {
                pendingLinkMessage = null;
                linkInProgress = false;
            }
        });
        return "Starting OneDrive device-code sign-in... run /yabm link again to see the code.";
    }

    /** Deletes the stored token. */
    public String unlink() {
        try {
            boolean removed = Files.deleteIfExists(tokenPath);
            return removed ? "OneDrive token removed." : "No OneDrive token stored.";
        } catch (Exception e) {
            LOGGER.warn("Could not delete token {}: {}", tokenPath, e.getMessage());
            return "Could not remove token: " + e.getMessage();
        }
    }

    /** Runs a backup immediately, bypassing the player gate when forced. */
    public synchronized String backupNow(boolean force, Consumer<String> out) {
        if (backupRunning) {
            return "A backup is already in progress.";
        }
        if (!force && config.onlyWhenPlayersOnline() && probe.playerCount() == 0) {
            return "No players online; use /yabm backup now --force to override.";
        }
        submitBackup(false, out);
        return "Backup started.";
    }

    /** Returns a local status summary; the remote count is refreshed in the background. */
    public String status() {
        YabmConfig cfg = config;
        long last = scheduler.lastRunAt();
        long now = probe.epochMillis();
        long next = last > 0 ? last + cfg.intervalMinutes() * 60_000L : now;
        int pending = journal.load(journalPath).size();
        boolean linked = tokenStore.load(tokenPath).isPresent();
        backgroundTasks.accept(this::refreshRemoteCount);
        int cachedRemote = remoteCount;
        return "interval: " + cfg.intervalMinutes() + "m"
                + ", players-only: " + cfg.onlyWhenPlayersOnline()
                + ", last run: " + (last > 0 ? Instant.ofEpochMilli(last) : "never")
                + ", next run: " + Instant.ofEpochMilli(Math.max(next, now))
                + ", pending uploads: " + pending
                + ", linked: " + linked
                + ", remote backups: " + (cachedRemote < 0 ? "unknown" : cachedRemote)
                + " (keep " + cfg.keepRemoteBackups() + ")"
                + ", target: " + targetLabel(cfg)
                + ", naming: " + cfg.backupPrefix() + "<" + cfg.backupTimestampFormat() + ">.zip"
                + ", upload: " + cfg.uploadToOnedrive()
                + ", delete local after upload: " + cfg.deleteLocalAfterUpload();
    }

    private void refreshRemoteCount() {
        try {
            remoteCount = cloud.listRemoteNames().size();
        } catch (Exception e) {
            LOGGER.warn("Could not list remote backups: {}", e.getMessage());
        }
    }

    /** Reloads config/yabm.json and rebuilds interval/gate/retention behavior. */
    public synchronized String reload() {
        if (!Files.isRegularFile(configPath)) {
            configManager.save(configPath, YabmConfig.DEFAULTS);
        }
        YabmConfig fresh = configManager.load(configPath);
        long last = scheduler.lastRunAt();
        boolean targetChanged = !fresh.onedriveStorage().equals(config.onedriveStorage())
                || !fresh.onedriveFolder().equals(config.onedriveFolder());
        this.config = fresh;
        this.scheduler = new BackupScheduler(fresh, probe, last);
        rebuildRunner();
        LOGGER.info("Reloaded config: interval {}m, keep {}", fresh.intervalMinutes(),
                fresh.keepRemoteBackups());
        return "Reloaded config: interval " + fresh.intervalMinutes() + "m, keep remote "
                + fresh.keepRemoteBackups() + ", upload " + fresh.uploadToOnedrive()
                + (targetChanged ? " — restart required for the new OneDrive target" : "");
    }

    /** Returns a non-null startup hint when OneDrive uploads are configured but not ready. */
    public String oneDriveStartupHint() {
        if (!config.uploadToOnedrive()) {
            return null;
        }
        if (config.onedriveClientId().isBlank()) {
            return "uploadToOnedrive is enabled but onedriveClientId is empty; "
                    + "set it in config/yabm.json first.";
        }
        if (tokenStore.load(tokenPath).isEmpty()) {
            return "OneDrive is not linked yet. Run /yabm link in the console or chat, "
                    + "open the printed URL, and enter the code to enable cloud backups.";
        }
        return null;
    }

    private String targetLabel(YabmConfig cfg) {
        if ("shared".equals(cfg.onedriveStorage()) && !cfg.onedriveShareUrl().isBlank()) {
            return "shared/<share link>";
        }
        return cfg.onedriveStorage() + "/" + cfg.onedriveFolder();
    }

    private void rebuildRunner() {
        this.runner = new BackupRunner(serverRoot, config, journalPath, journal, retryPolicy,
                cloud, archiver, saveCoordinator, notify);
    }

    private void submitBackup(boolean scheduled, Consumer<String> out) {
        backupRunning = true;
        backupExecutor.execute(() -> {
            try {
                BackupRunner.Result result = runner.run();
                switch (result) {
                    case RAN -> {
                        scheduler.markRunExecuted();
                        saveLastRun(probe.epochMillis());
                        backgroundTasks.accept(this::refreshRemoteCount);
                        out.accept("Backup cycle finished.");
                    }
                    case BLOCKED -> {
                        pendingRetryAt = probe.epochMillis() + PENDING_RETRY_DELAY_MS;
                        out.accept("Backup blocked by pending uploads; will retry shortly.");
                    }
                    case FAILED -> {
                        pendingRetryAt = probe.epochMillis() + PENDING_RETRY_DELAY_MS;
                        out.accept("Backup failed; will retry shortly.");
                    }
                }
            } catch (Exception e) {
                LOGGER.warn("Backup cycle error: {}", e.getMessage(), e);
                pendingRetryAt = probe.epochMillis() + PENDING_RETRY_DELAY_MS;
                out.accept("Backup failed: " + e.getMessage());
            } finally {
                backupRunning = false;
            }
        });
    }

    private boolean hasLivePending() {
        List<PendingBackup> pending = journal.load(journalPath);
        return pending.stream()
                .anyMatch(p -> p.consecutiveFailures() < RetryPolicy.MAX_CONSECUTIVE_FAILURES
                        && Files.exists(p.localPath()));
    }

    private long loadLastRunAt() {
        try {
            if (!Files.isRegularFile(lastRunPath)) {
                return 0L;
            }
            return Long.parseLong(Files.readString(lastRunPath).trim());
        } catch (Exception e) {
            LOGGER.warn("Could not read last-run timestamp {}: {}", lastRunPath, e.getMessage());
            return 0L;
        }
    }

    private void saveLastRun(long epochMillis) {
        try {
            Files.createDirectories(lastRunPath.getParent());
            Files.writeString(lastRunPath, Long.toString(epochMillis));
        } catch (Exception e) {
            LOGGER.warn("Could not persist last-run timestamp {}: {}", lastRunPath, e.getMessage());
        }
    }
}
