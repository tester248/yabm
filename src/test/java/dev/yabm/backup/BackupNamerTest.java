package dev.yabm.backup;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackupNamerTest {

    @Test
    void defaultEpochNameAndRoundTrip() {
        BackupNamer namer = new BackupNamer("yabm-", "epoch", "");
        assertEquals("yabm-1234567890.zip", namer.name(1234567890L));
        assertEquals(1234567890L, namer.epochOf("yabm-1234567890.zip"));
    }

    @Test
    void customPrefixAndPattern() {
        BackupNamer namer = new BackupNamer("snap-", "yyyyMMdd-HHmmss", "");
        String name = namer.name(0L); // 1970-01-01T00:00:00Z
        assertEquals("snap-19700101-000000.zip", name);
        assertEquals(0L, namer.epochOf(name));
    }

    @Test
    void timezoneChangesRenderedTime() {
        BackupNamer utc = new BackupNamer("yabm-", "yyyyMMdd-HHmmss", "UTC");
        BackupNamer ny = new BackupNamer("yabm-", "yyyyMMdd-HHmmss", "America/New_York");
        // 1970-01-01T00:00:00Z is 1969-12-31 19:00 in New York.
        assertEquals("yabm-19700101-000000.zip", utc.name(0L));
        assertEquals("yabm-19691231-190000.zip", ny.name(0L));
        assertEquals(0L, ny.epochOf("yabm-19691231-190000.zip"));
    }

    @Test
    void foreignAndMalformedNamesAreNotOurs() {
        BackupNamer namer = new BackupNamer("yabm-", "epoch", "");
        assertEquals(Long.MIN_VALUE, namer.epochOf("notes.txt"));
        assertEquals(Long.MIN_VALUE, namer.epochOf("yabm-notanumber.zip"));
        assertEquals(Long.MIN_VALUE, namer.epochOf("yabm-123.zip.extra"));
        assertEquals(Long.MIN_VALUE, namer.epochOf("other-123.zip"));
        assertFalse(namer.isBackupName("yabm-1.zip"), "epoch 1 is not a plausible backup");
        assertFalse(namer.isBackupName("yabm-99999999999999.zip"), "far-future epoch rejected");
    }

    @Test
    void plausibleTimestampsAreRecognized() {
        BackupNamer namer = new BackupNamer("yabm-", "epoch", "");
        assertTrue(namer.isBackupName("yabm-" + System.currentTimeMillis() + ".zip"));
        assertTrue(namer.isBackupName(
                "yabm-" + (System.currentTimeMillis() - 10L * 24 * 3600 * 1000) + ".zip"));
    }

    @Test
    void uniquenessSuffixParsesBack() {
        BackupNamer namer = new BackupNamer("yabm-", "epoch", "");
        assertEquals(1000L, namer.epochOf("yabm-1000-2.zip"));
        assertEquals(Long.MIN_VALUE, namer.epochOf("yabm-1000-abc.zip"));
    }
}
