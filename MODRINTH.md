# YABM — Yet Another Backup Mod

**Whole-server-directory ZIP backups, uploaded straight to OneDrive.** Every backup is a plain `.zip` of your entire server folder — world, mods, configs, everything — so restoring or migrating is just *unzip and start*. No incremental chains, no custom formats, no special restore tooling.

Server-side Fabric mod for **Minecraft 26.2 and 26.3** (one jar works on both).

## Features

- 🗜️ **Plain ZIP of the whole server directory** — restore with any unzip tool
- ☁️ **OneDrive offload** via Microsoft Graph with resumable chunked uploads
- 🔁 **Keep-N rotation** in the cloud (oldest backups pruned automatically)
- 👥 **Player-gated schedule** — backups only run when someone is online (configurable)
- ⏰ **Catch-up after restarts** for missed backup slots
- 🔒 **Save-lockdown archiving** — `/save-all flush` + `/save-off` while zipping, `/save-on` after
- 📤 **Crash-safe upload queue** — failed uploads stay on disk and retry before new backups are made
- 📁 **Choose the OneDrive target** — the private app folder, any folder in your drive, or a folder shared with you (paste its share link)
- 🏷️ **Custom file naming** — prefix, date/time pattern and timezone
- 💬 **Quiet by default** — errors in chat, full detail in the console; optional debug mode
- 🧩 **Automatic config migration** — new options are added to your existing config on update

## Commands

All require operator/admin permission:

| Command | What it does |
|---|---|
| `/yabm link` | Sign in to OneDrive with a device code (URL + code) |
| `/yabm unlink` | Remove the saved token |
| `/yabm backup now` | Back up now (respects the no-player gate) |
| `/yabm backup now --force` | Back up immediately even with 0 players |
| `/yabm status` | Config, last/next run, target, pending uploads, remote count |
| `/yabm reload` | Reload `config/yabm.json` |
| `/yabm help` | List all commands |

## Quick start

1. Drop the jar into `mods/` (Fabric API required) and start the server once — `config/yabm.json` is generated with comments for every option.
2. Run `/yabm link`, open the printed URL, enter the code, and approve.
3. Backups run on the configured interval (default 60 min) while players are online. Use `/yabm backup now --force` to test immediately.

A shared community Azure app ID is preconfigured, so most users never touch Azure. Advanced users can register their own app and set `onedriveClientId`.

## Restoring a backup

1. Download `yabm-<timestamp>.zip` from your OneDrive target folder.
2. Unzip it into an empty server directory.
3. Adjust `server.properties` if needed and start the server.
4. Run `/yabm link` once on the restored server — the OAuth token is deliberately **not** included in backups (it is a secret), so it must be re-linked.

Backups are verified during development with byte-for-byte SHA-256 restore checks and a full restore-and-boot smoke test.

## Security & privacy

- The OneDrive token is stored in `config/onedrive-token.json` with owner-only permissions and is **always excluded** from archives.
- The default scope is `Files.ReadWrite.AppFolder` — YABM can only touch its own `Apps/YABM` folder.
- Custom/shared folders require the broader `Files.ReadWrite` scope, which is clearly documented.
- Remote pruning only deletes files matching your configured YABM naming scheme with a plausible timestamp; unrelated files are never touched.

## Requirements

- Minecraft Java Edition **26.2 or 26.3** dedicated server
- Fabric Loader ≥ 0.19.3 and Fabric API for your version
- Java 25
- Outbound HTTPS to `graph.microsoft.com` and `login.microsoftonline.com`

## Links

- Source code & issue tracker: <https://github.com/tester248/yabm>
- Releases: <https://github.com/tester248/yabm/releases>
- Full documentation: <https://github.com/tester248/yabm#readme>

License: **Apache-2.0**
