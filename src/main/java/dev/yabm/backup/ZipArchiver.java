package dev.yabm.backup;

import dev.yabm.config.YabmConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Streams the server directory into a plain ZIP archive, applying
 * {@link ExcludeMatcher} rules and a free-space guard.
 */
public class ZipArchiver implements Archiver {

    private static final Logger LOGGER = LoggerFactory.getLogger("yabm");
    private static final long MIN_FREE_BYTES = 100L * 1024 * 1024;
    private static final double SPACE_FACTOR = 1.2;

    @FunctionalInterface
    public interface FreeSpaceProbe {
        long usableBytes(Path path);
    }

    public static class ArchiveException extends RuntimeException {
        public ArchiveException(String message) {
            super(message);
        }
    }

    private final FreeSpaceProbe probe;

    public ZipArchiver() {
        this(path -> {
            try {
                return Files.getFileStore(path).getUsableSpace();
            } catch (IOException e) {
                return 0L;
            }
        });
    }

    public ZipArchiver(FreeSpaceProbe probe) {
        this.probe = probe;
    }

    public ArchiveResult archive(Path root, Path outputDir, YabmConfig cfg) {
        root = root.toAbsolutePath().normalize();
        outputDir = outputDir.toAbsolutePath().normalize();

        long estimate;
        try (Stream<Path> walk = Files.walk(root)) {
            estimate = walk.filter(Files::isRegularFile)
                    .mapToLong(p -> {
                        try {
                            return Files.size(p);
                        } catch (IOException e) {
                            return 0L;
                        }
                    }).sum();
        } catch (IOException e) {
            throw new ArchiveException("Failed to size server directory: " + e.getMessage());
        }

        long needed = Math.max(MIN_FREE_BYTES, (long) (estimate * SPACE_FACTOR));
        if (probe.usableBytes(root) < needed) {
            throw new ArchiveException("Insufficient free disk space: need ~" + needed + " bytes");
        }

        long epoch = System.currentTimeMillis();
        BackupNamer namer = new BackupNamer(cfg.backupPrefix(), cfg.backupTimestampFormat(),
                cfg.backupTimezoneId());
        Path target = uniqueTarget(outputDir, namer, epoch);
        Path tmp = outputDir.resolve(target.getFileName() + ".tmp");

        try {
            Files.createDirectories(outputDir);
            long entryCount;
            try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(tmp));
                 Stream<Path> walk = Files.walk(root)) {
                zos.setLevel(cfg.compressLevel());
                entryCount = writeTree(root, outputDir, cfg, walk, zos);
            }
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return new ArchiveResult(target, entryCount, Files.size(target));
        } catch (IOException e) {
            throw new ArchiveException("Archive failed: " + e.getMessage());
        } finally {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
            }
        }
    }

    private Path uniqueTarget(Path outputDir, BackupNamer namer, long epoch) {
        int counter = 0;
        Path candidate;
        do {
            candidate = outputDir.resolve(namer.name(epoch, counter));
            counter++;
        } while (Files.exists(candidate));
        return candidate;
    }

    private long writeTree(Path root, Path outputDir, YabmConfig cfg, Stream<Path> walk, ZipOutputStream zos)
            throws IOException {
        long count = 0;
        var paths = walk.sorted(Comparator.comparing(Path::toString)).toList();
        for (Path path : paths) {
            Path abs = path.toAbsolutePath().normalize();
            if (abs.equals(outputDir) || abs.startsWith(outputDir)) {
                continue;
            }
            if (ExcludeMatcher.isExcluded(abs, root, cfg.excludePaths())) {
                continue;
            }
            String rel = root.relativize(abs).toString().replace('\\', '/');
            if (Files.isDirectory(abs)) {
                if (!rel.isEmpty()) {
                    zos.putNextEntry(new ZipEntry(rel + "/"));
                    zos.closeEntry();
                    count++;
                }
                continue;
            }
            zos.putNextEntry(new ZipEntry(rel));
            Files.copy(abs, zos);
            zos.closeEntry();
            count++;
        }
        return count;
    }
}
