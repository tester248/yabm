package dev.yabm.backup;

import dev.yabm.config.YabmConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ZipArchiverTest {

    @TempDir
    Path tmp;

    Path root;
    Path outputDir;
    YabmConfig cfg;

    @BeforeEach
    void setUp() throws Exception {
        root = tmp.resolve("server");
        Files.createDirectories(root.resolve("world/region"));
        Files.createDirectories(root.resolve("mods"));
        Files.createDirectories(root.resolve("logs"));
        Files.createDirectories(root.resolve("config"));
        Files.writeString(root.resolve("world/level.dat"), "level");
        Files.writeString(root.resolve("world/region/r.0.0.mca"), "regiondata");
        Files.writeString(root.resolve("mods/fabric-api.jar"), "jar");
        Files.writeString(root.resolve("whitelist.json"), "[]");
        Files.writeString(root.resolve("logs/latest.log"), "log");
        Files.writeString(root.resolve("config/onedrive-token.json"), "SECRET");
        Files.writeString(root.resolve("config/yabm-state.json"), "{}");
        Files.writeString(root.resolve("config/yabm-last-run"), "123");
        Files.writeString(root.resolve("config/yabm.json"), "{}");

        outputDir = tmp.resolve("backups");
        Files.createDirectories(outputDir);
        cfg = new YabmConfig(60, true, outputDir, java.util.List.of("backups", "logs", "whitelist.json"),
                true, true, 3, 6, "", "approot", "", "",
                false, "yabm-", "epoch", "");
    }

    @Test
    void excludesConfiguredPatterns() throws Exception {
        ArchiveResult result = new ZipArchiver().archive(root, outputDir, cfg);
        var names = entryNames(result.archivePath());
        assertFalse(names.contains("logs/latest.log"), "logs should be excluded");
        assertFalse(names.contains("whitelist.json"), "whitelist.json should be excluded");
        assertTrue(names.contains("world/region/r.0.0.mca"));
    }

    @Test
    void alwaysExcludesTokenAndJournal() throws Exception {
        ArchiveResult result = new ZipArchiver().archive(root, outputDir, cfg);
        var names = entryNames(result.archivePath());
        assertFalse(names.contains("config/onedrive-token.json"));
        assertFalse(names.contains("config/yabm-state.json"));
        assertFalse(names.contains("config/yabm-last-run"));
        assertTrue(names.contains("config/yabm.json"));
    }

    @Test
    void archiveContainsRestOfTree() throws Exception {
        ArchiveResult result = new ZipArchiver().archive(root, outputDir, cfg);
        Set<String> expected = Set.of(
                "world/level.dat",
                "world/region/r.0.0.mca",
                "mods/fabric-api.jar",
                "config/yabm.json",
                "world/",
                "world/region/",
                "mods/",
                "config/"
        );
        assertEquals(expected, entryNames(result.archivePath()));
    }

    @Test
    void zipIsReadableStandalone() throws Exception {
        ArchiveResult result = new ZipArchiver().archive(root, outputDir, cfg);
        try (ZipFile zf = new ZipFile(result.archivePath().toFile())) {
            ZipEntry e = zf.getEntry("world/level.dat");
            assertEquals("level", new String(zf.getInputStream(e).readAllBytes()));
        }
    }

    @Test
    void insufficientDiskThrows() {
        ZipArchiver archiver = new ZipArchiver(p -> 0L);
        assertThrows(ZipArchiver.ArchiveException.class, () -> archiver.archive(root, outputDir, cfg));
    }

    @Test
    void restoredTreeMatchesByteForByte() throws Exception {
        // Overwrite fixtures with non-trivial binary content.
        byte[] big = new byte[300_000];
        new java.util.Random(42).nextBytes(big);
        Files.write(root.resolve("world/region/r.0.0.mca"), big);
        Files.write(root.resolve("mods/fabric-api.jar"), new byte[]{0, 1, 2, (byte) 0xFF, 0});

        ArchiveResult result = new ZipArchiver().archive(root, outputDir, cfg);

        Path restore = tmp.resolve("restore");
        try (ZipFile zf = new ZipFile(result.archivePath().toFile())) {
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                Path target = restore.resolve(e.getName());
                if (e.isDirectory()) {
                    Files.createDirectories(target);
                    continue;
                }
                Files.createDirectories(target.getParent());
                Files.copy(zf.getInputStream(e), target);
            }
        }

        // Every archived file must match the source exactly.
        try (ZipFile zf = new ZipFile(result.archivePath().toFile())) {
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (e.isDirectory()) {
                    continue;
                }
                byte[] fromZip = zf.getInputStream(e).readAllBytes();
                byte[] source = Files.readAllBytes(root.resolve(e.getName()));
                byte[] restored = Files.readAllBytes(restore.resolve(e.getName()));
                assertEquals(java.util.Arrays.toString(sha256(source)),
                        java.util.Arrays.toString(sha256(fromZip)), "zip entry altered: " + e.getName());
                assertEquals(java.util.Arrays.toString(fromZip),
                        java.util.Arrays.toString(restored), "restored file differs: " + e.getName());
            }
        }
        assertEquals(big.length, Files.size(restore.resolve("world/region/r.0.0.mca")));
    }

    private static byte[] sha256(byte[] data) throws Exception {
        return java.security.MessageDigest.getInstance("SHA-256").digest(data);
    }

    private Set<String> entryNames(Path zip) throws Exception {
        Set<String> names = new HashSet<>();
        try (ZipFile zf = new ZipFile(zip.toFile())) {
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                names.add(en.nextElement().getName());
            }
        }
        return names;
    }
}
