package dev.yabm.state;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackupJournalTest {

    @TempDir
    Path tmp;

    private Path journalPath() {
        return tmp.resolve("yabm-state.json");
    }

    @Test
    void roundTripsPendingList() {
        BackupJournal journal = new BackupJournal();
        List<PendingBackup> pending = List.of(
                new PendingBackup(Path.of("/srv/backups/yabm-1.zip"), "yabm-1.zip", 1),
                new PendingBackup(Path.of("/srv/backups/yabm-2.zip"), "yabm-2.zip", 0)
        );
        journal.save(journalPath(), pending);
        assertEquals(pending, journal.load(journalPath()));
    }

    @Test
    void corruptJournalYieldsEmpty() throws Exception {
        Files.writeString(journalPath(), "### not json");
        assertEquals(List.of(), new BackupJournal().load(journalPath()));
    }

    @Test
    void missingJournalYieldsEmpty() {
        assertEquals(List.of(), new BackupJournal().load(journalPath()));
    }

    @Test
    void atomicWriteLeavesFileOnFailure() throws Exception {
        // saving into a path whose parent is a file must fail without clobbering anything
        Path bad = tmp.resolve("notdir");
        Files.writeString(bad, "i am a file");
        assertThrows(RuntimeException.class, () -> new BackupJournal().save(bad.resolve("x.json"),
                List.of(new PendingBackup(Path.of("a"), "a", 0))));
        assertFalse(Files.exists(bad.resolve("x.json")));
    }

    @Test
    void blocksWhenFailuresBelowCap() {
        assertTrue(new RetryPolicy().shouldBlockNewBackups(
                List.of(new PendingBackup(Path.of("a"), "a", 2))));
        assertFalse(new RetryPolicy().shouldBlockNewBackups(
                List.of(new PendingBackup(Path.of("a"), "a", 3))));
        assertFalse(new RetryPolicy().shouldBlockNewBackups(List.of()));
    }

    @Test
    void successResetsCounter() {
        PendingBackup p = new PendingBackup(Path.of("a"), "a", 2);
        assertEquals(0, new RetryPolicy().markSuccess(p).consecutiveFailures());
        assertEquals(3, new RetryPolicy().markFailure(p).consecutiveFailures());
    }
}
