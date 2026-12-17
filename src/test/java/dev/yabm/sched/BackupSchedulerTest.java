package dev.yabm.sched;

import dev.yabm.config.YabmConfig;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackupSchedulerTest {

    private static final long MINUTE = 60_000L;
    private static final long INTERVAL = 60 * MINUTE;

    private static final YabmConfig GATED = new YabmConfig(60, true, Path.of("backups"),
            List.of(), true, true, 3, 6, "", "approot", "", "",
            false, "yabm-", "epoch", "");
    private static final YabmConfig UNGATED = new YabmConfig(60, false, Path.of("backups"),
            List.of(), true, true, 3, 6, "", "approot", "", "",
            false, "yabm-", "epoch", "");

    private static class FakeProbe implements ServerProbe {
        boolean running = true;
        int players = 0;
        long now = 0;

        public boolean isServerRunning() {
            return running;
        }

        public int playerCount() {
            return players;
        }

        public long epochMillis() {
            return now;
        }
    }

    @Test
    void noBackupWhenNoPlayersAndGateOn() {
        FakeProbe probe = new FakeProbe();
        probe.players = 0;
        probe.now = 10 * INTERVAL;
        BackupScheduler sched = new BackupScheduler(GATED, probe, 0L);
        assertFalse(sched.shouldRunNow());
    }

    @Test
    void backupWhenPlayersOnlineAndIntervalElapsed() {
        FakeProbe probe = new FakeProbe();
        probe.players = 1;
        probe.now = 2 * INTERVAL;
        BackupScheduler sched = new BackupScheduler(GATED, probe, 0L);
        assertTrue(sched.shouldRunNow());
    }

    @Test
    void catchUpFiresOnceAfterStart() {
        FakeProbe probe = new FakeProbe();
        probe.players = 1;
        probe.now = 10 * INTERVAL;
        BackupScheduler sched = new BackupScheduler(GATED, probe, 0L);
        sched.onServerStart();
        assertTrue(sched.shouldRunNow());
        sched.markRunExecuted();
        assertFalse(sched.shouldRunNow());
    }

    @Test
    void strictScheduleNoCatchUpWhenGateOff() {
        FakeProbe probe = new FakeProbe();
        probe.players = 1;
        probe.now = 10 * INTERVAL;
        BackupScheduler sched = new BackupScheduler(UNGATED, probe, 0L);
        sched.onServerStart();
        assertTrue(sched.shouldRunNow());
        sched.markRunExecuted();
        assertFalse(sched.shouldRunNow());
    }

    @Test
    void neverTwoRunsInSameTick() {
        FakeProbe probe = new FakeProbe();
        probe.players = 0;
        probe.now = 2 * INTERVAL;
        BackupScheduler sched = new BackupScheduler(GATED, probe, 0L);
        assertFalse(sched.shouldRunNow());
        probe.players = 1;
        assertTrue(sched.shouldRunNow());
        sched.markRunExecuted();
        assertFalse(sched.shouldRunNow());
    }
}
