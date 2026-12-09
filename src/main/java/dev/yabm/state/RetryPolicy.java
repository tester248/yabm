package dev.yabm.state;

import java.util.List;

/**
 * Retry policy for pending uploads.
 *
 * <p>New backups are blocked while any pending file has fewer than 3 consecutive
 * failures (so the retry gets a chance before fresh backups are produced). At 3
 * failures the pending entry no longer blocks, preventing starvation.
 */
public class RetryPolicy {

    public static final int MAX_CONSECUTIVE_FAILURES = 3;

    public boolean shouldBlockNewBackups(List<PendingBackup> pending) {
        return pending.stream().anyMatch(p -> p.consecutiveFailures() < MAX_CONSECUTIVE_FAILURES);
    }

    public PendingBackup markFailure(PendingBackup p) {
        return new PendingBackup(p.localPath(), p.remoteName(), p.consecutiveFailures() + 1);
    }

    public PendingBackup markSuccess(PendingBackup p) {
        return new PendingBackup(p.localPath(), p.remoteName(), 0);
    }
}
