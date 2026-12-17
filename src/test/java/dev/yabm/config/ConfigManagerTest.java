package dev.yabm.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigManagerTest {

    @TempDir
    Path tmp;

    @Test
    void defaultsWhenFileMissing() {
        YabmConfig cfg = new ConfigManager().load(tmp.resolve("nope.json"));
        assertEquals(YabmConfig.DEFAULTS, cfg);
    }

    @Test
    void validatesIntervalAndKeep() throws Exception {
        Path p = tmp.resolve("c.json");
        Files.writeString(p, """
                {
                  "intervalMinutes": 0,
                  "keepRemoteBackups": 0
                }
                """);
        YabmConfig cfg = new ConfigManager().load(p);
        assertEquals(1, cfg.intervalMinutes());
        assertEquals(1, cfg.keepRemoteBackups());
    }

    @Test
    void malformedJsonFallsBackToDefaults() throws Exception {
        Path p = tmp.resolve("bad.json");
        Files.writeString(p, "not json at all");
        YabmConfig cfg = new ConfigManager().load(p);
        assertEquals(YabmConfig.DEFAULTS, cfg);
    }

    @Test
    void roundTripsFile() {
        Path p = tmp.resolve("round.json");
        YabmConfig in = new YabmConfig(120, false, Path.of("bk"), java.util.List.of("a", "b"),
                true, false, 5, 9, "client-123", "drive", "Documents/Minecraft",
                "https://onedrive.live.com/shared?id=abc",
                false, "snap-", "yyyyMMdd-HHmmss", "UTC");
        new ConfigManager().save(p, in);
        assertEquals(in, new ConfigManager().load(p));
    }

    @Test
    void parsesStorageModeAndFolder() throws Exception {
        Path p = tmp.resolve("storage.json");
        Files.writeString(p, """
                {
                  "onedriveStorage": "shared",
                  "onedriveFolder": "My SMP Backups"
                }
                """);
        YabmConfig cfg = new ConfigManager().load(p);
        assertEquals("shared", cfg.onedriveStorage());
        assertEquals("My SMP Backups", cfg.onedriveFolder());
    }

    @Test
    void invalidStorageFallsBackToApproot() throws Exception {
        Path p = tmp.resolve("badstorage.json");
        Files.writeString(p, """
                {
                  "onedriveStorage": "floppy"
                }
                """);
        YabmConfig cfg = new ConfigManager().load(p);
        assertEquals("approot", cfg.onedriveStorage());
        assertEquals("", cfg.onedriveFolder());
    }

    @Test
    void firstRunWritesCommentedDefault() throws Exception {
        Path p = tmp.resolve("new.json");
        new ConfigManager().writeDefaultConfig(p);
        String file = Files.readString(p);
        assertTrue(file.contains("//"), "generated config should include comments");
        assertTrue(file.contains("onedriveClientId"), "generated config should include client id");
        assertTrue(file.contains("onedriveStorage"), "generated config should include storage mode");
        assertEquals(YabmConfig.DEFAULTS, new ConfigManager().load(p));
    }

    @Test
    void loadToleratesCommentsAndAppliesOverrides() throws Exception {
        Path p = tmp.resolve("commented.json");
        Files.writeString(p, """
                {
                  // schedule comment
                  "intervalMinutes": 30,
                  /* block comment */
                  "onedriveStorage": "drive",
                  "onedriveFolder": "Documents/Minecraft"
                }
                """);
        YabmConfig cfg = new ConfigManager().load(p);
        assertEquals(30, cfg.intervalMinutes());
        assertEquals("drive", cfg.onedriveStorage());
        assertEquals("Documents/Minecraft", cfg.onedriveFolder());
    }

    @Test
    void parsesShareUrlAndTrims() throws Exception {
        Path p = tmp.resolve("share.json");
        Files.writeString(p, """
                {
                  "onedriveStorage": "shared",
                  "onedriveFolder": "ignored",
                  "onedriveShareUrl": "  https://onedrive.live.com/shared?id=abc  "
                }
                """);
        YabmConfig cfg = new ConfigManager().load(p);
        assertEquals("shared", cfg.onedriveStorage());
        assertEquals("https://onedrive.live.com/shared?id=abc", cfg.onedriveShareUrl());
    }

    @Test
    void invalidTimestampPatternFallsBackToEpoch() throws Exception {
        Path p = tmp.resolve("badts.json");
        Files.writeString(p, """
                {
                  "backupPrefix": "snap-",
                  "backupTimestampFormat": "not a pattern [",
                  "backupTimezoneId": "Not/AZone"
                }
                """);
        YabmConfig cfg = new ConfigManager().load(p);
        assertEquals("snap-", cfg.backupPrefix());
        assertEquals("epoch", cfg.backupTimestampFormat());
        assertEquals("", cfg.backupTimezoneId());
    }

    @Test
    void parsesBackupNamingKeys() throws Exception {
        Path p = tmp.resolve("naming.json");
        Files.writeString(p, """
                {
                  "backupPrefix": "snap-",
                  "backupTimestampFormat": "yyyy-MM-dd-HHmmss",
                  "backupTimezoneId": "UTC"
                }
                """);
        YabmConfig cfg = new ConfigManager().load(p);
        assertEquals("snap-", cfg.backupPrefix());
        assertEquals("yyyy-MM-dd-HHmmss", cfg.backupTimestampFormat());
        assertEquals("UTC", cfg.backupTimezoneId());
    }

    @Test
    void migrateOldConfigAddsNewParamsWhileKeepingExistingValues() throws Exception {
        Path p = tmp.resolve("old.json");
        Files.writeString(p, """
                {
                  "intervalMinutes": 30,
                  "myCustomKey": "keep me"
                }
                """);
        YabmConfig cfg = new ConfigManager().load(p);

        // New parameters now present with defaults.
        assertEquals(false, cfg.debugMode());
        assertEquals("yabm-", cfg.backupPrefix());
        assertEquals("epoch", cfg.backupTimestampFormat());
        // Existing values preserved.
        assertEquals(30, cfg.intervalMinutes());
        // Template comments preserved and unknown key retained in the rewritten file.
        String after = Files.readString(p);
        assertTrue(after.contains("// How often scheduled backups run"), after);
        assertTrue(after.contains("\"myCustomKey\": \"keep me\""), after);
        assertTrue(after.contains("\"debugMode\": false"), after);
        assertTrue(after.contains("\"excludePaths\": [\"backups\", \"logs\"]"), after);
    }

    @Test
    void currentConfigIsNotRewritten() throws Exception {
        Path p = tmp.resolve("current.json");
        new ConfigManager().writeDefaultConfig(p);
        String before = Files.readString(p);
        new ConfigManager().load(p);
        assertEquals(before, Files.readString(p), "up-to-date config must not be rewritten");
    }

    @Test
    void migrateKeepsUserValuesForExistingKeys() throws Exception {
        Path p = tmp.resolve("partial.json");
        Files.writeString(p, """
                {"backupPrefix":"ctslts-","backupTimestampFormat":"yyyyMMdd-HHmmss"}
                """);
        YabmConfig cfg = new ConfigManager().load(p);
        assertEquals("ctslts-", cfg.backupPrefix());
        assertEquals("yyyyMMdd-HHmmss", cfg.backupTimestampFormat());
        String after = Files.readString(p);
        assertTrue(after.contains("\"backupPrefix\": \"ctslts-\""), after);
        assertTrue(after.contains("\"debugMode\": false"), after);
    }

    @Test
    void defaultClientIdIsDrawnFromConstant() {
        assertEquals(YabmConfig.DEFAULT_ONEDRIVE_CLIENT_ID, YabmConfig.DEFAULTS.onedriveClientId());
    }
}
