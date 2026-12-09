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
    /**
     * Client ID of the shared community Azure app shipped with YABM. Users
     * link their own Microsoft account against this app (device-code flow);
     * the Files.ReadWrite.AppFolder scope keeps every user's data inside
     * their own OneDrive app folder. Set to "" to require users to bring
     * their own app registration.
     */
    public static final String DEFAULT_ONEDRIVE_CLIENT_ID =
            "f413499a-13b7-493a-82a1-531618a877bf";

    public static final YabmConfig DEFAULTS = new YabmConfig(
            60, true, Path.of("backups"), List.of("backups", "logs"),
            true, true, 3, 6, DEFAULT_ONEDRIVE_CLIENT_ID);
}
