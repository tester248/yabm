package dev.yabm.state;

import java.nio.file.Path;

/**
 * A local archive awaiting cloud upload.
 *
 * @param localPath           path of the zip on disk
 * @param remoteName          filename used in the cloud
 * @param consecutiveFailures consecutive failed upload attempts
 */
public record PendingBackup(Path localPath, String remoteName, int consecutiveFailures) {
}
