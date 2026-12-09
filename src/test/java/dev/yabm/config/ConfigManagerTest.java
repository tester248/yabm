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
                true, false, 5, 9, "client-123", "drive", "Documents/Minecraft");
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
    void defaultClientIdIsDrawnFromConstant() {
        assertEquals(YabmConfig.DEFAULT_ONEDRIVE_CLIENT_ID, YabmConfig.DEFAULTS.onedriveClientId());
    }
}
