package dev.yabm.backup;

import dev.yabm.config.YabmConfig;

import java.nio.file.Path;

/**
 * Seam over whole-directory archiving so orchestration is testable without
 * touching the real filesystem walk in unit tests.
 */
public interface Archiver {

    ArchiveResult archive(Path root, Path outputDir, YabmConfig cfg);
}
