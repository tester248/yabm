# YABM — Yet Another Backup Mod

A server-only Fabric mod for Minecraft 26.2/26.3 that backs up the **entire server
directory** as a plain ZIP, uploads it to **OneDrive**, deletes the local copy
after a confirmed upload, and keeps only the newest N backups in the cloud.

- **Whole-server ZIPs:** world, mods, config, libraries — everything. Each
  archive is standalone: restore or migrate by unzipping it anywhere. No
  incremental chains, no custom formats, no mod needed to restore.
- **Scheduled and gated:** runs every `intervalMinutes`, only while at least
  one player is online. Missed slots trigger one catch-up backup after
  startup, once a player is online.
- **OneDrive:** Microsoft Graph with device-code OAuth. Uploads are confined
  to the app's dedicated folder by the `Files.ReadWrite.AppFolder` scope.
- **Keep-N rotation:** the oldest cloud backups beyond the limit are deleted.
- **Crash-safe upload queue:** a failed upload keeps the local ZIP and is
  retried before the next new backup; after 3 consecutive failures new
  backups resume so the schedule cannot starve.

## Requirements

- Minecraft 26.2 or 26.3 (Java Edition dedicated server)
- Fabric Loader ≥ 0.19.3, Fabric API ≥ 0.157.0+26.2
- Java 25
- Outbound HTTPS to `graph.microsoft.com` and `login.microsoftonline.com`

## Installation

1. Copy `yabm-<version>.jar` into your server's `mods/` folder (alongside
   Fabric API).
2. Start the server once — `config/yabm.json` is generated with defaults.
3. Run `/yabm link`, open the printed URL, and enter the printed code. The
   token is stored in `config/onedrive-token.json` (mode 0600). The community
   app is the default; you only need to create your own Azure registration if
   you choose not to use it (see below).
4. Backups start on the configured schedule. Use `/yabm status` to confirm.

If `uploadToOnedrive` is `false`, YABM only writes local ZIPs and never
deletes them after a run — useful for offline servers or testing.

## OneDrive setup

YABM authenticates as a **public client** with the device-code flow, so no
client secret or redirect URI is ever needed.

### Community app (default, recommended)

YABM ships with a shared **community app registration**. You don't need to
create anything: run `/yabm link`, open the printed URL, enter the code, and
you're done.

How this stays safe with a shared app:

- The client ID is public by design (it is embedded in the mod); it is not a
  secret.
- The only permission requested is **`Files.ReadWrite.AppFolder`**, which is
  delegated and per-account. When you sign in, the app can only reach *your*
  own folder at `Apps/YABM` in *your* OneDrive. The mod authors never see
  your token, your file names, or your files — and a copied client ID can
  only ever reach the copycat's own folder.
- No OneDrive file outside your app folder is ever readable or writable.

### Bring your own Azure app (optional)

If you prefer not to use the community app (for example, because your
organization requires it), create your own registration and put its client ID
in `onedriveClientId`:

1. Go to <https://portal.azure.com> → **App registrations** → **New
   registration**.
2. Name it anything (this becomes the OneDrive folder name under
   `Apps/<name>`). Supported account types: **Personal Microsoft accounts
   only** (or "Accounts in any organizational directory and personal
   Microsoft accounts" if you need both).
3. Leave **Redirect URI** empty.
4. Open **Authentication** → **Advanced settings** → set **Allow public
   client flows** to **Yes** → Save.
5. Open **API permissions** → **Add a permission** → **Microsoft Graph** →
   **Delegated permissions** → add `Files.ReadWrite.AppFolder`. You can also
   add `offline_access` here, though YABM requests it at runtime.
6. Copy the **Application (client) ID** from the Overview page into
   `config/yabm.json`:

   ```json
   "onedriveClientId": "00000000-0000-0000-0000-000000000000"
   ```

Only add delegated scopes your own app needs; keep `Files.ReadWrite.AppFolder`
the narrowest permission that works — it is the whole point of the app-folder
confinement. No admin consent is required for personal accounts.

### Privacy note

As the owner of an app registration you can see Entra **sign-in logs** for it
(which accounts attempted to authenticate, when, and from where) — metadata
only. If you register and publish your own app under your Microsoft account,
this applies to your registration. YABM itself stores the OAuth token only in
`config/onedrive-token.json` on the server (mode 0600) and never transmits it
anywhere except to Microsoft's token endpoint. Mod authors cannot see your
token or your files.

## Configuration (`config/yabm.json`)

| Key | Default | Meaning |
|---|---|---|
| `intervalMinutes` | 60 | Scheduled backup interval (minutes, ≥ 1) |
| `onlyWhenPlayersOnline` | true | Skip scheduled backups when nobody is online |
| `backupDirectory` | `backups` | Local archive directory, relative to the server root |
| `excludePaths` | `["backups","logs"]` | Relative paths or directory names excluded from ZIPs |
| `uploadToOnedrive` | true | Upload archives to OneDrive |
| `deleteLocalAfterUpload` | true | Delete the local ZIP after a confirmed upload |
| `keepRemoteBackups` | 3 | Max archives kept in OneDrive (≥ 1); oldest are pruned |
| `compressLevel` | 6 | ZIP compression level (0–9) |
| `onedriveClientId` | community app | Azure app client ID ("" = not configured) |
| `onedriveStorage` | `approot` | OneDrive target: `approot` (app folder), `drive` (any folder), `shared` (shared with you) |
| `onedriveFolder` | `""` | `approot`: sub-path inside the app folder; `drive`: absolute path below the drive root; `shared`: display name of a shared folder |
| `onedriveShareUrl` | `""` | OneDrive sharing link for `shared` mode (recommended; takes precedence over the name) |
| `debugMode` | `false` | Broadcast verbose per-step backup progress to chat; when false, players only see errors and warnings (console always logs everything) |
| `backupPrefix` | `yabm-` | Prefix of backup file names |
| `backupTimestampFormat` | `epoch` | `epoch` or a Java date/time pattern (e.g. `yyyy-MM-dd-HHmmss`) |
| `backupTimezoneId` | `""` | IANA zone id for the timestamp pattern; empty = server zone |

`/yabm reload` applies interval, gate, exclusions, upload/delete flags and
keep-N immediately. Changing `onedriveClientId`, `onedriveStorage`, or
`onedriveFolder` requires a server restart (the OneDrive target is bound at
startup; `/yabm reload` warns about this).

New parameters added by newer versions of the mod are merged into an existing
`config/yabm.json` automatically on startup (with documented defaults),
keeping your values, comments, and any custom keys.

### Chat verbosity

By default (`debugMode: false`) players only see errors and warnings in chat
(upload failures, link problems). Progress messages — "Backup started",
"Archive created", "Pruned remote backup", "Backup complete" — are logged to
the console but not broadcast. Set `debugMode: true` to broadcast them too.

### OneDrive target folders

The `onedriveStorage` mode chooses where uploads land:

- **`approot` (default)** — inside the app folder (`Apps/YABM`). Set
  `onedriveFolder` to a sub-path such as `backups/season2`; folders are
  created automatically. Scope stays `Files.ReadWrite.AppFolder` — the
  narrowest option.
- **`drive`** — any absolute path in your drive, e.g.
  `onedriveFolder: "Documents/Minecraft"` (created automatically). This
  requires the broader `Files.ReadWrite` scope.
- **`shared`** — a folder someone shared with you. **Best**: right-click the
  folder in OneDrive → Share → Copy link, and paste it in `onedriveShareUrl`.
  It should look like
  `https://1drv.ms/f/c/.../Ig...?e=...` — do **not** paste the
  `onedrive.live.com/shared?id=...` URL that it opens into in a browser; the
  Graph API cannot resolve that form. Or set `onedriveFolder` to the folder's
  display name as a fallback. Requires `Files.ReadWrite`.

Switching to `drive` or `shared` changes the OAuth scope, so re-run
`/yabm unlink` then `/yabm link` to re-consent. The mod still only deletes
`yabm-*.zip` files in that folder and never touches anything else, but the
token has drive-wide capability in these modes — accept that risk deliberately.

`/yabm status` shows the resolved target (e.g. `target: drives/Documents/Minecraft`)
and the active naming scheme (e.g. `naming: yabm-<epoch>.zip`).

For `shared` mode, the folder can be configured two ways:
- `onedriveShareUrl` — paste the folder's OneDrive **Share link**
  (right-click → Share → Copy link; it starts with `https://1drv.ms/`). This
  is resolved via Graph's official `/shares` endpoint, so it is exact and
  unambiguous. Recommended.
- `onedriveFolder` — the folder's display name as it appears in "Shared with
  me". YABM then probes several routes; on some personal-account shares a path
  route is required, and the log notes which one worked
  (`Shared folder '...' reachable via ...`).

If a share can't be reached at all, uploads are queued locally and the log
lists every route that was tried.

> **Authentication is always required.** A shared folder's "anyone with the
> link can edit" permission is a OneDrive permission on the folder; it does
> not grant anonymous API access. Microsoft Graph requires an OAuth bearer
> token for every request, so `/yabm link` is **mandatory** even for shared
> folders — the account must be one that has access to the share.

## Retention and deletion safety

Remote pruning only ever deletes files that match your configured naming
scheme **and** parse as a plausible recent backup timestamp (`backupPrefix`
+ `backupTimestampFormat` + within the last year). Everything else in the
target folder — foreign files, old unrelated archives, non-matching names —
is never touched. The plan is to verify against the remote listing, so it
works even if the local journal is lost.

## Backup file naming

Names follow `<backupPrefix><timestamp>.zip`. The timestamp is either the
epoch milliseconds (`backupTimestampFormat: "epoch"`) or any Java date/time
pattern — the same letters as SimpleDateFormat, e.g. `yyyy-MM-dd-HHmmss`
(also `HH`, `mm`, `ss`, `SSS`, `yyyy`, `MM`, `dd`, `z`, ...). Examples with
`backupPrefix: "ctslts-"`:

| Format | Example filename |
|---|---|
| `epoch` (default) | `ctslts-1796850000000.zip` |
| `yyyy-MM-dd-HHmmss` | `ctslts-2026-12-09-213000.zip` |
| `yyyyMMdd'-b'HHmm` | `ctslts-20261209-b2130.zip` |

Notes:

- Use at least minute/second precision: two backups in the same unit would
  produce the same name, and the cloud's replace-conflict would overwrite the
  older one. If a name already exists locally, a numeric suffix (`-2`) is
  added automatically.
- Retention pruning sorts by the timestamp portion, so any parseable,
  monotonic pattern works. Files that don't match your naming scheme are
  never deleted.
- `backupTimezoneId` shifts the rendered time (IANA id such as `UTC` or
  `America/New_York`), matching DriveBackupV2's timezone option.

A whole-server ZIP is roughly the size of the server directory (world, mods,
libraries). Size `keepRemoteBackups` so that N × ZIP size fits your OneDrive
quota — the default of 3 suits a ~1–1.5 GB ZIP on a 5 GB free account.

The following state files are **always excluded** from archives:

- `config/onedrive-token.json` — OAuth token (never back this up)
- `config/yabm-state.json` — pending-upload journal
- `config/yabm-last-run` — scheduler catch-up marker

`config/yabm.json` contains only the public client ID and is included.

## Commands

All commands require admin (permission level 3) and run on the server:

| Command | Description |
|---|---|
| `/yabm link` | Start device-code login; URL and code are printed to chat/console |
| `/yabm unlink` | Delete the stored OneDrive token |
| `/yabm backup now` | Run a backup now (respects the no-player gate) |
| `/yabm backup now --force` | Run now even with zero players |
| `/yabm status` | Config, last/next run, pending uploads, link state, remote count |
| `/yabm reload` | Reload `config/yabm.json` |
| `/yabm help` | List all commands (also shown by bare `/yabm`) |

## How a backup runs

1. If players are online (or the gate is off) and a slot is due, the backup
   starts on a background thread.
2. `/save-all flush` then `/save-off` run in one server-thread task. This
   flushes the world and disables saving; on 26.2/26.3 `/save-off` also makes the
   chunk manager skip unload processing (verified during the smoke test), so
   chunks are not rewritten while the ZIP is being read.
3. The whole server directory is streamed into
   `backups/yabm-<epoch-ms>.zip` using a temp file and atomic rename. The
   `backups` directory, `logs`, and the state files above are skipped.
4. `/save-on` resumes saving.
5. The ZIP is uploaded in 5 MiB resumable chunks to the OneDrive app folder
   as `yabm-<epoch-ms>.zip`, replacing any stale partial file.
6. On success, remote backups beyond `keepRemoteBackups` are deleted (oldest
   by timestamp suffix); then the local ZIP is deleted if configured.

A failed upload leaves the ZIP on disk, records it in
`config/yabm-state.json`, and retries it before the next new backup. Warnings
tell you when to re-run `/yabm link` if the token expired.

The backup filename is the server's epoch milliseconds, so archives sort
chronologically by name even across machines.

## Restore / migration

1. Download the desired `yabm-<timestamp>.zip` from the OneDrive app folder
   (`Apps/<your app name>`).
2. Unzip it into an empty directory.
3. Adjust `server.properties` (port, MOTD, etc.) if needed.
4. Start the server normally. No YABM install or conversion step is required.
5. Re-run `/yabm link` once: the OneDrive OAuth token is deliberately
   excluded from backups for security, so a restored server has no token
   until you link again. Uploads will resume after that.

The archive is a complete server folder, including `world/`, `mods/`,
`config/`, `libraries/`, and the Fabric launcher files. To migrate hosts, copy
the unzipped directory and start it there.

The smoke test verifies this path automatically: it extracts a backup and
compares every archive entry against the restored file by SHA-256 (byte for
byte), then boots the restored server to confirm it works.

## Smoke test

`tests/smoke/verify.sh` runs an end-to-end check on a disposable Fabric
server: commands, player gate, forced backup, `/save-off` ordering, ZIP
integrity/exclusions, and restore-and-boot. See
[`tests/smoke/README.md`](tests/smoke/README.md).

## Building

```bash
./gradlew build
# jar at build/libs/yabm-<version>.jar
```

Requires JDK 25. The build pins Loom 1.17.21 and Minecraft 26.3; see
`gradle.properties`. The declared range is `>=26.2 <26.4`, and the same jar is
smoke-tested on both 26.2 and 26.3 servers. To move to a newer Minecraft,
bump `minecraft_version`, `loader_version`, and `fabric_version` together,
then run the tests and smoke script.

Releasing and publishing to Modrinth: see [PUBLISHING.md](PUBLISHING.md).

## Limitations

- No proxy support in v1; the JVM needs direct HTTPS access to Microsoft.
- OneDrive only (the `CloudTarget` seam keeps other providers possible).
- The interval is in whole minutes; minimum is 1 minute.
- With the player gate enabled, a server with no players makes no scheduled
  backups, by design.
- During the save-off window, the server keeps running and changes stay in
  memory until `/save-on`; a crash in that window behaves like any crash.

## License

Apache-2.0. See [LICENSE](LICENSE) and [NOTICE](NOTICE).
