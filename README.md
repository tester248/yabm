# YABM — Yet Another Backup Mod

A server-only Fabric mod for Minecraft 26.2 that backs up the **entire server directory** as a plain ZIP, uploads it to **OneDrive**, deletes the local copy after a confirmed upload, and keeps only the newest N backups in the cloud.

- Whole-server ZIPS: world, mods, config — everything. Each archive is standalone: restore or migrate by unzipping it anywhere. No incremental chains, no custom formats, no mod needed to restore.
- Scheduled backups gated on at least one player online; missed slots catch up once on startup.
- OneDrive upload via Microsoft Graph (device-code login). Uploads land in the app's dedicated OneDrive folder only.
- Keep-N rotation in the drive.

## Requirements

- Minecraft 26.2 (Java Edition, dedicated server)
- Fabric Loader ≥ 0.19.3, Fabric API ≥ 0.157.0+26.2
- Java 25

## Installation

1. Copy `yabm-<version>.jar` into your server's `mods/` folder.
2. Start the server once — `config/yabm.json` is generated.
3. Link OneDrive: run `/yabm link` and follow the printed URL/code.
4. Backups start on the configured schedule.

## OneDrive setup (Azure app registration)

The mod uses device-code OAuth. You need a free Azure app registration:

1. portal.azure.com → App registrations → New registration
2. Name: anything; Account type: **Personal Microsoft accounts only**; Redirect URI: leave empty
3. Authentication → Advanced → **Allow public client flows: Yes**
4. API permissions → Add permission → Microsoft Graph → Delegated → add
   `Files.ReadWrite.AppFolder` and `offline_access` (remove defaults you don't need)
5. Copy the Application (client) ID into `onedriveClientId` in `config/yabm.json`

The `Files.ReadWrite.AppFolder` scope confines YABM to its own app folder — it cannot read or write any other OneDrive files, even if the token leaks.

## Configuration (`config/yabm.json`)

| Key | Default | Meaning |
|---|---|---|
| `intervalMinutes` | 60 | Scheduled backup interval |
| `onlyWhenPlayersOnline` | true | Skip scheduled backups when nobody is online |
| `backupDirectory` | `backups` | Where local archives are written |
| `excludePaths` | `["backups","logs"]` | Relative paths/dirs to exclude from archives |
| `uploadToOnedrive` | true | Upload archives to OneDrive |
| `deleteLocalAfterUpload` | true | Delete the local archive after confirmed upload |
| `keepRemoteBackups` | 3 | Max archives kept in OneDrive (oldest pruned) |
| `compressLevel` | 6 | ZIP compression level (0–9) |
| `onedriveClientId` | "" | Azure app client ID |

The token file (`config/onedrive-token.json`) and the state journal (`config/yabm-state.json`) are **always excluded** from archives.

## Commands

| Command | Description |
|---|---|
| `/yabm link` | Start OneDrive device-code login |
| `/yabm unlink` | Remove the saved token |
| `/yabm backup now [--force]` | Run a backup now (`--force` ignores the no-player gate) |
| `/yabm status` | Config, last/next run, pending uploads, remote count |
| `/yabm reload` | Reload config |

## Restore / migration

Download the newest `yabm-<timestamp>.zip` (from the YABM app folder) and unzip it over a fresh server directory. The archive is a complete server folder — start the server as usual.

## Building

```bash
./gradlew build
# jar at build/libs/yabm-<version>.jar
```

## License

Apache-2.0. See LICENSE and NOTICE.
