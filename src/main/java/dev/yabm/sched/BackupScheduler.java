package dev.yabm.sched;

import dev.yabm.config.YabmConfig;

/**
 * Decides when a backup should run: at most once per interval, gated on
 * players being online, with a one-shot catch-up after server start if the
 * last scheduled slot was missed.
 */
public class BackupScheduler {

    private final YabmConfig config;
    private final ServerProbe probe;
    private long lastRunAt;
    private boolean catchUpPending;

    public BackupScheduler(YabmConfig config, ServerProbe probe, long initialLastRunAt) {
        this.config = config;
        this.probe = probe;
        this.lastRunAt = initialLastRunAt;
    }

    /** Called once on server start; arms catch-up if the last slot was missed. */
    public void onServerStart() {
        if (probe.epochMillis() - lastRunAt >= intervalMillis()) {
            catchUpPending = true;
        }
    }

    /** Called every server tick; a no-op while state lives in {@link #shouldRunNow()}. */
    public void tick() {
    }

    public boolean shouldRunNow() {
        if (!probe.isServerRunning()) {
            return false;
        }
        if (config.onlyWhenPlayersOnline() && probe.playerCount() == 0) {
            return false;
        }
        if (catchUpPending) {
            return true;
        }
        return probe.epochMillis() - lastRunAt >= intervalMillis();
    }

    /** Records that a backup ran now. */
    public void markRunExecuted() {
        lastRunAt = probe.epochMillis();
        catchUpPending = false;
    }

    public long lastRunAt() {
        return lastRunAt;
    }

    private long intervalMillis() {
        return config.intervalMinutes() * 60_000L;
    }
}
