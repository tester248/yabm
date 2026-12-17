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
 * @param onedriveStorage       OneDrive target: "approot" (default), "drive", or "shared"
 * @param onedriveFolder        For approot: sub-path inside the app folder; for drive:
 *                              absolute path below the drive root; for shared:
 *                              display name of a folder shared with the user
 * @param onedriveShareUrl      optional OneDrive sharing link resolving the target
 *                              folder for "shared" mode (takes precedence over
 *                              onedriveFolder); e.g. https://onedrive.live.com/shared?id=...
 * @param debugMode             show verbose per-step backup progress in chat
 *                              (started/archive/pruned/completed). Default false:
 *                              players only see errors and warnings.
 * @param backupPrefix          prefix for backup file names (default "yabm-")
 * @param backupTimestampFormat timestamp part: "epoch" (default) or a Java
 *                              date/time pattern such as "yyyy-MM-dd-HHmmss"
 * @param backupTimezoneId      IANA zone id for the timestamp pattern, e.g.
 *                              "UTC"; empty = the server's default zone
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
        String onedriveClientId,
        String onedriveStorage,
        String onedriveFolder,
        String onedriveShareUrl,
        boolean debugMode,
        String backupPrefix,
        String backupTimestampFormat,
        String backupTimezoneId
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
            true, true, 3, 6, DEFAULT_ONEDRIVE_CLIENT_ID, "approot", "", "",
            false, "yabm-", "epoch", "");
}
