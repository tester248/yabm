package dev.yabm.backup;

import java.nio.file.Path;

/**
 * Result of a completed archive run.
 *
 * @param archivePath path of the created zip
 * @param entryCount  number of entries written
 * @param bytes       size of the zip on disk
 */
public record ArchiveResult(Path archivePath, long entryCount, long bytes) {
}
