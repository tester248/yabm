package dev.yabm.backup;

import dev.yabm.config.YabmConfig;
import dev.yabm.state.BackupJournal;
import dev.yabm.state.PendingBackup;
import dev.yabm.state.RetryPolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;

/**
 * Orchestrates one backup cycle.
 *
 * <p>Rules:
 * <ul>
 *   <li>If a run is already in progress, {@link Result#BLOCKED} is returned.</li>
 *   <li>If any pending upload has fewer than 3 consecutive failures, those are
 *       attempted first and no new archive is produced in the same cycle. If
 *       any live pending remains after the attempts, the cycle is
 *       {@link Result#BLOCKED} (new backups blocked until cleared).</li>
 *   <li>Otherwise a new archive is produced under the {@link SaveCoordinator}
 *       write-freeze, uploaded, pruned to keep-N, and the local copy is
 *       deleted if configured.</li>
 * </ul>
 */
public class BackupRunner {

    private static final Logger LOGGER = LoggerFactory.getLogger("yabm");

    public enum Result {
        RAN,
        BLOCKED,
        FAILED
    }

    private final Path serverRoot;
    private final YabmConfig config;
    private final Path journalPath;
    private final BackupJournal journal;
    private final RetryPolicy retryPolicy;
    private final CloudTarget cloud;
    private final Archiver archiver;
    private final SaveCoordinator saveCoordinator;
    private final Consumer<String> notify;

    private boolean inProgress;

    public BackupRunner(Path serverRoot, YabmConfig config, Path journalPath, BackupJournal journal,
                        RetryPolicy retryPolicy, CloudTarget cloud, Archiver archiver,
                        SaveCoordinator saveCoordinator, Consumer<String> notify) {
        this.serverRoot = serverRoot.toAbsolutePath().normalize();
        this.config = config;
        this.journalPath = journalPath;
        this.journal = journal;
        this.retryPolicy = retryPolicy;
        this.cloud = cloud;
        this.archiver = archiver;
        this.saveCoordinator = saveCoordinator;
        this.notify = notify;
    }

    public Result run() {
        if (inProgress) {
            return Result.BLOCKED;
        }
        inProgress = true;
        try {
            List<PendingBackup> pending = journal.load(journalPath);
            List<PendingBackup> live = pending.stream()
                    .filter(p -> p.consecutiveFailures() < RetryPolicy.MAX_CONSECUTIVE_FAILURES)
                    .toList();

            if (!live.isEmpty()) {
                return retryPending(live);
            }
            return createNewBackup();
        } finally {
            inProgress = false;
        }
    }

    private Result retryPending(List<PendingBackup> live) {
        List<PendingBackup> remaining = new ArrayList<>();
        for (PendingBackup p : live) {
            if (!Files.exists(p.localPath())) {
                continue; // local archive gone; drop from journal
            }
            if (cloud.upload(p.localPath(), p.remoteName())) {
                notify.accept("Uploaded pending backup " + p.remoteName());
                if (config.deleteLocalAfterUpload()) {
                    deleteLocal(p.localPath());
                }
            } else {
                remaining.add(retryPolicy.markFailure(p));
                notify.accept("Upload failed for pending backup " + p.remoteName()
                        + " (attempt " + (p.consecutiveFailures() + 1) + "/"
                        + RetryPolicy.MAX_CONSECUTIVE_FAILURES + ")");
            }
        }
        journal.save(journalPath, remaining);
        return remaining.isEmpty() ? Result.RAN : Result.BLOCKED;
    }

    private Result createNewBackup() {
        if (!config.uploadToOnedrive() && !cloud.listRemoteNames().isEmpty()) {
            // remote list used only for pruning; harmless if upload disabled
        }

        ArchiveResult archive;
        saveCoordinator.freezeWrites();
        try {
            archive = archiver.archive(serverRoot, config.backupDirectory(), config);
        } finally {
            saveCoordinator.resumeWrites();
        }

        String remoteName = archive.archivePath().getFileName().toString();
        if (config.uploadToOnedrive()) {
            if (!cloud.upload(archive.archivePath(), remoteName)) {
                List<PendingBackup> pending = new ArrayList<>(journal.load(journalPath));
                pending.add(new PendingBackup(archive.archivePath(), remoteName, 0));
                journal.save(journalPath, pending);
                notify.accept("Upload failed for " + remoteName + "; kept locally and queued for retry");
                return Result.RAN;
            }
            pruneRemote(remoteName);
            if (config.deleteLocalAfterUpload()) {
                deleteLocal(archive.archivePath());
            }
        }
        notify.accept("Backup complete: " + remoteName);
        return Result.RAN;
    }

    private void pruneRemote(String justUploaded) {
        int keep = config.keepRemoteBackups();
        List<String> names = new ArrayList<>();
        for (String name : cloud.listRemoteNames()) {
            if (epochOf(name) != Long.MIN_VALUE) {
                names.add(name);
            }
        }
        if (epochOf(justUploaded) != Long.MIN_VALUE && !names.contains(justUploaded)) {
            names.add(justUploaded);
        }
        names.sort(Comparator.comparingLong(BackupRunner::epochOf).reversed());
        if (names.size() <= keep) {
            return;
        }
        for (String old : names.subList(keep, names.size())) {
            cloud.deleteRemote(old);
            notify.accept("Pruned remote backup " + old);
        }
    }

    private static long epochOf(String remoteName) {
        String prefix = "yabm-";
        if (remoteName.startsWith(prefix) && remoteName.endsWith(".zip")) {
            try {
                return Long.parseLong(remoteName.substring(prefix.length(), remoteName.length() - 4));
            } catch (NumberFormatException ignored) {
            }
        }
        return Long.MIN_VALUE;
    }

    private void deleteLocal(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (Exception e) {
            LOGGER.warn("Could not delete local archive {}: {}", path, e.getMessage());
        }
    }
}
