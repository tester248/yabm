package dev.yabm.config;

import java.nio.file.Path;
import java.util.List;

/**
 * Immutable configuration for YABM.
 *
 * @param intervalMinutes       backup interval in minutes (>= 1)
 * @param onlyWhenPlayersOnline only run scheduled backups when players are online
 * @param backupDirectory       directory for local archives, relative to server root
 * @param excludePaths          relative paths/directories to exclude from archives
 * @param uploadToOnedrive      upload archives to OneDrive after creation
 * @param deleteLocalAfterUpload delete the local archive after a confirmed upload
 * @param keepRemoteBackups     maximum archives kept in OneDrive (>= 1)
 * @param compressLevel         ZIP compression level 0-9
 * @param onedriveClientId      Azure app client ID for OneDrive OAuth
 */
public record YabmConfig(
        int intervalMinutes,
        boolean onlyWhenPlayersOnline,
        Path backupDirectory,
        List<String> excludePaths,
        boolean uploadToOnedrive,
        boolean deleteLocalAfterUpload,
        int keepRemoteBackups,
        int compressLevel,
        String onedriveClientId
) {
    public static final YabmConfig DEFAULTS = new YabmConfig(
            60, true, Path.of("backups"), List.of("backups", "logs"),
            true, true, 3, 6, "");
}
