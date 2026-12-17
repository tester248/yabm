package dev.yabm.backup;

import dev.yabm.config.YabmConfig;
import dev.yabm.state.BackupJournal;
import dev.yabm.state.PendingBackup;
import dev.yabm.state.RetryPolicy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackupRunnerTest {

    @TempDir
    Path tmp;

    Path root;
    Path backupDir;
    Path journalPath;
    YabmConfig cfg;

    FakeCloud cloud;
    FakeSaveCoordinator saveCoord;
    RecordingArchiver archiver;
    StringBuilder notes;

    @BeforeEach
    void setUp() throws Exception {
        root = tmp.resolve("server");
        Files.createDirectories(root);
        backupDir = tmp.resolve("backups");
        Files.createDirectories(backupDir);
        journalPath = tmp.resolve("yabm-state.json");
        cfg = new YabmConfig(60, true, backupDir, List.of("backups", "logs"),
                true, true, 3, 6, "", "approot", "", "",
                false, "yabm-", "epoch", "");
        cloud = new FakeCloud();
        saveCoord = new FakeSaveCoordinator();
        archiver = new RecordingArchiver(backupDir, saveCoord.events);
        notes = new StringBuilder();
    }

    private BackupRunner runner() {
        return new BackupRunner(root, cfg, journalPath, new BackupJournal(), new RetryPolicy(),
                cloud, archiver, saveCoord, msg -> notes.append(msg).append('\n'));
    }

    private PendingBackup pendingLocal(String name, int failures) throws Exception {
        Path f = backupDir.resolve(name);
        Files.writeString(f, "data");
        return new PendingBackup(f, name, failures);
    }

    @Test
    void pendingUploadRetriedBeforeNewBackup() throws Exception {
        backupJournal().save(journalPath, List.of(pendingLocal("yabm-1.zip", 0)));
        cloud.uploadResult = true;

        assertEquals(BackupRunner.Result.RAN, runner().run());

        assertTrue(backupJournal().load(journalPath).isEmpty(), "journal should empty after success");
        assertEquals(1, cloud.uploaded.size());
        assertEquals(0, archiver.archiveCalls, "no new archive when pending upload succeeded");
    }

    @Test
    void failedUploadKeepsLocalAndJournal() throws Exception {
        PendingBackup p = pendingLocal("yabm-1.zip", 0);
        backupJournal().save(journalPath, List.of(p));
        cloud.uploadResult = false;

        assertEquals(BackupRunner.Result.BLOCKED, runner().run());

        assertTrue(Files.exists(p.localPath()), "local file must survive failed upload");
        List<PendingBackup> after = backupJournal().load(journalPath);
        assertEquals(1, after.size());
        assertEquals(1, after.get(0).consecutiveFailures());
        assertEquals(0, archiver.archiveCalls);
    }

    @Test
    void pendingSuccessClearsWithoutNewArchive() throws Exception {
        backupJournal().save(journalPath, List.of(pendingLocal("yabm-1.zip", 2)));

        assertEquals(BackupRunner.Result.RAN, runner().run());

        assertTrue(backupJournal().load(journalPath).isEmpty());
        assertEquals(0, archiver.archiveCalls);
    }

    @Test
    void afterThreeFailuresNewBackupsProceed() throws Exception {
        backupJournal().save(journalPath, List.of(pendingLocal("yabm-1.zip", 3)));
        cloud.uploadResult = true;

        assertEquals(BackupRunner.Result.RAN, runner().run());

        assertEquals(1, archiver.archiveCalls);
        assertEquals(1, cloud.uploaded.size());
    }

    @Test
    void concurrentRunReturnsBlocked() throws Exception {
        BackupRunner runner = runner();
        // Reentrant trigger: archiving invokes run() again.
        archiver.onArchive = () -> assertEquals(BackupRunner.Result.BLOCKED, runner.run());

        assertEquals(BackupRunner.Result.RAN, runner.run());
        assertEquals(1, archiver.archiveCalls);
    }

    @Test
    void successDeletesLocalThenPrunesRemote() throws Exception {
        Files.writeString(backupDir.resolve("yabm-1.zip"), "data");
        archiver.remoteName = "yabm-1.zip";
        cloud.remoteNames = new ArrayList<>(List.of(
                "yabm-1797084194191.zip", "yabm-1797084195191.zip", "yabm-1797084196191.zip", "yabm-1797084197191.zip"));
        cloud.uploadResult = true;

        assertEquals(BackupRunner.Result.RAN, runner().run());

        assertFalse(Files.exists(backupDir.resolve("yabm-1.zip")), "local deleted after upload");
        assertTrue(cloud.deleted.contains("yabm-1797084194191.zip"), "oldest remote pruned");
        // keep=3 among plausible YABM names; the just-uploaded file (named with a
        // non-plausible epoch in this fixture) is retained along with them.
        assertEquals(4, cloud.remoteNames.size());
        assertTrue(cloud.remoteNames.contains("yabm-1.zip"));
    }

    @Test
    void saveOffLockdownWrapsArchive() throws Exception {
        archiver.remoteName = "yabm-99.zip";
        cloud.uploadResult = true;

        assertEquals(BackupRunner.Result.RAN, runner().run());

        assertEquals(List.of("freeze", "archive", "resume"), saveCoord.events);
    }

    @Test
    void pruneIgnoresForeignRemoteFiles() throws Exception {
        archiver.remoteName = "yabm-1797084197191.zip";
        cloud.remoteNames = new ArrayList<>(List.of(
                "yabm-1797084194191.zip", "yabm-1797084195191.zip", "yabm-1797084196191.zip", "notes.txt"));
        cloud.uploadResult = true;

        assertEquals(BackupRunner.Result.RAN, runner().run());

        assertTrue(cloud.deleted.contains("yabm-1797084194191.zip"), "oldest YABM archive pruned");
        assertFalse(cloud.deleted.contains("notes.txt"), "foreign files are never pruned");
        assertTrue(cloud.remoteNames.contains("notes.txt"));
        assertEquals(3, cloud.remoteNames.stream().filter(n -> n.startsWith("yabm-")).count());
    }

    @Test
    void notificationsOnStartArchiveAndCompletion() throws Exception {
        archiver.remoteName = "yabm-42.zip";
        cloud.uploadResult = true;

        assertEquals(BackupRunner.Result.RAN, runner().run());

        String text = notes.toString();
        assertTrue(text.contains("Backup started"), text);
        assertTrue(text.contains("Archive created: yabm-42.zip"), text);
        assertTrue(text.contains("Backup complete: yabm-42.zip"), text);
    }

    private BackupJournal backupJournal() {
        return new BackupJournal();
    }

    static class FakeCloud implements CloudTarget {
        boolean uploadResult = true;
        List<String> uploaded = new ArrayList<>();
        List<String> deleted = new ArrayList<>();
        List<String> remoteNames = new ArrayList<>();

        public boolean upload(Path localFile, String remoteName) {
            uploaded.add(remoteName);
            if (uploadResult && !remoteNames.contains(remoteName)) {
                remoteNames.add(remoteName);
            }
            return uploadResult;
        }

        public void deleteRemote(String remoteName) {
            deleted.add(remoteName);
            remoteNames.remove(remoteName);
        }

        public List<String> listRemoteNames() {
            return new ArrayList<>(remoteNames);
        }
    }

    static class FakeSaveCoordinator implements SaveCoordinator {
        List<String> events = new ArrayList<>();

        public void freezeWrites() {
            events.add("freeze");
        }

        public void resumeWrites() {
            events.add("resume");
        }
    }

    static class RecordingArchiver implements Archiver {
        final Path backupDir;
        final List<String> events;
        int archiveCalls = 0;
        String remoteName = "yabm-7.zip";
        Runnable onArchive = () -> {
        };

        RecordingArchiver(Path backupDir, List<String> events) {
            this.backupDir = backupDir;
            this.events = events;
        }

        public ArchiveResult archive(Path root, Path outputDir, YabmConfig cfg) {
            archiveCalls++;
            events.add("archive");
            onArchive.run();
            Path f = backupDir.resolve(remoteName);
            try {
                Files.writeString(f, "zip");
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
            return new ArchiveResult(f, 1, 3);
        }
    }
}
