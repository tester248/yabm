# YABM — Yet Another Backup Mod — Design

Date: 2026-12-09
Status: Draft for approval
Author: Ashwin (tester248) + agent

## Intent and why

The user runs a Fabric dedicated server (Minecraft 26.2) at `~/ctslts` and
wants a backup mod that:

- backs up the **entire server directory** (world, mods, config, etc.) as a
  plain ZIP, **not** just the world folder;
- does **no incremental/differential/chained backups** — every archive is a
  complete, self-contained snapshot;
- never requires the mod to restore: any ZIP tool works, so the server can be
  recovered or migrated to new hosting by downloading and unzipping;
- runs on a schedule, **only while at least one player is online**;
- **uploads each backup to OneDrive immediately** (Microsoft Graph);
- **deletes the local copy after a successful upload**;
- **keeps only the N most recent backups in OneDrive** and prunes older ones.

This is the "DriveBackupV2" behavioral model, but as a Fabric mod for
26.2/26.3. No existing mod provides OneDrive + whole-directory + keep-N on
26.x (checked Modrinth/CurseForge, Dec 2026): X Backup (OneDrive) is stale at
1.21.x and AGPL; Chronos (26.x) is Google Drive only; Bkups has no cloud;
JEB is S3/WebDAV; DriveBackupV2 is Paper-only.

## Goals

- Whole-server-directory ZIP backups that are portable standalone archives.
- Scheduled backups gated on ≥1 player online, with manual trigger.
- OneDrive upload via Microsoft Graph, device-code OAuth, resumable upload
  session for large files.
- Post-upload local deletion (configurable) and remote retention to newest N.
- Config-driven, server-only Fabric mod, minimal dependencies, Java 25.
- Clean Apache-2.0 codebase, licensed reuse with attribution, best git
  practices (documented below).

## Non-goals / anti-goals

- No incremental/differential backups, no backup chains, no custom archive
  formats (no SBK/ZSTD deltas), no chunk-level restore.
- No restore UI/GUI; restore is "unzip the file".
- No client-side features; no Bukkit/Paper/Forge/NeoForge support.
- No multi-cloud providers in v1 (architecture should not preclude later).
- No bundling of secrets; tokens stored in a 0600-permission file.

## Constraints

- Minecraft 26.2 target (user's live server); **26.3-ready** by keeping code
  version-agnostic and documenting the bump process.
- Java 25 (MC 26.2 requirement); Loom 1.17+ (current stable 1.18), Gradle 9.x
  (Fabric docs: Loom 1.17 + Gradle 9.5.1 at time of writing; pins verified at
  build time).
- Fabric API dependency: declare minimum `0.157.0+26.2` (what the server has
  installed), test against the latest 26.2 line.
- OneDrive: Azure app registration (free) with **personal Microsoft account**
  support; public client (mobile/desktop) for device-code flow.
- Runtime network access to `graph.microsoft.com`; no proxy support in v1.
- Server resources: 8 cores / 15 GB RAM; zip/upload work on a background
  thread with minimal tick impact. Expected archive size ~1–1.5 GB
  (world alone is 1.1 GB); OneDrive free tier 5 GB → keep-N default 3.

## Approach (chosen)

**B — new lean mod from scratch, reusing proven Apache-2.0 patterns.** The
user picked this over:

- **A: fork SimpleBackups-Fabric** (the mod the user examined). It has solid
  scheduling/retention but is world-only by design, built around
  full/incremental/differential chains, an SBK format, and merging machinery —
  precisely what we don't want. We'd delete more than we keep, and still write
  all cloud code from scratch. Rejected.
- **C: update X Backup to 26.x.** Only mod with native OneDrive, but stale
  (Jan 2026, 1.21.x), AGPL-3.0 (copyleft), built around incremental chunk
  restore. High porting risk, wrong feature model. Rejected.

Where useful, we reuse Apache-2.0 patterns from SimpleBackups (scheduling
shape, storage-limit thinking, config layout) with attribution in NOTICE.

## Architecture

Mod id: `yabm` (package `dev.yabm` — to confirm; else `io.github.tester248.yabm`).

### Components

1. **YabmMod** — entrypoint (`ModInitializer`), wires lifecycle, commands.
2. **Config** — `config/yabm.json` (load/save, validated defaults, reload
   command). Fields:
   - `intervalMinutes` (default 60; ≥1)
   - `onlyWhenPlayersOnline` (default true)
   - `backupDirectory` (default `<server>/backups`)
   - `excludePaths` (default: `["backups", "logs"]` — relative patterns)
   - `uploadToOnedrive` (default true)
   - `deleteLocalAfterUpload` (default true)
   - `keepRemoteBackups` (default 3, ≥1)
   - `compressLevel` (default 6)
   - `onedriveClientId` (string, set by user after Azure registration)
3. **BackupScheduler** — tick-based; computes next-run time; runs the backup
   job on a dedicated executor when due and (if configured) players online.
4. **BackupRunner** — orchestrates: flush world save → archive → upload →
   local cleanup → remote prune → notify. Never deletes a local file unless
   its upload was confirmed.
5. **ZipArchiver** — streams the server directory into `backups/yabm-<ts>.zip`
   using JDK `ZipOutputStream`; applies exclude patterns; checks free disk
   space before starting; writes to a temp name and atomically renames.
6. **OneDriveClient** — minimal Microsoft Graph REST client on JDK
   `java.net.http.HttpClient` (no heavy SDK dependency):
   - device-code OAuth (`/common/oauth2/v2.0/devicecode` + polling token
     endpoint); refresh-token exchange; token persisted to
     `config/onedrive-token.json` (0600).
   - upload via **createUploadSession** (resumable, ~5 MB chunks) — chosen
     for 1 GB+ files and failure recovery.
   - delete remote item; list children to compute remote retention.
   - Scope: **`Files.ReadWrite.AppFolder`** (delegated) → uploads land in the
     app's dedicated OneDrive folder; even a leaked token cannot touch other
     files. This is the key security choice.
7. **RetentionManager** — after a confirmed upload, if remote count > keep-N,
   delete oldest remote items; if `deleteLocalAfterUpload`, delete local zip.
8. **Commands** (server-only, `yabm` root):
   - `/yabm link` — start device-code auth (prints URL + code; polls).
   - `/yabm unlink` — remove stored token.
   - `/yabm backup now` — run a backup immediately (respects no-player gate
     unless forced flag).
   - `/yabm status` — config, next run, last backup, remote count.
   - `/yabm reload` — reload config.

### Backup flow (per run)

The "save-off lockdown" approach is adopted (user-approved): the vanilla
`/save-off` freeze during archiving eliminates the torn-read race while the
server keeps running.

1. If due and (players online or gate off) → proceed; else reschedule.
2. Execute via server command dispatcher: `/save-all` (flush everything
   synchronously), then `/save-off` (freeze disk writes). Verify on the
   test server that 26.2 `save-off` also suppresses chunk-unload writes.
3. Zip whole server dir (minus excludes) → `backups/yabm-<ts>.zip`, temp-
   then-rename. (Archive integrity verified by completing the zip stream;
   zip entry count logged.)
4. `/save-on` to resume (also re-flushes).
5. Upload via Graph upload session to app folder with filename
   `yabm-<ts>.zip` (retries reuse the same remote filename, replacing any
   stale partial upload in the app folder).
6. On success: prune remote to keep-N (list + delete oldest, by name/ts).
   Then delete local zip if configured.
7. On upload failure: keep the local zip; record it in the state journal as
   pending; retry before the next new backup is produced.

### Pending-upload journal and retry policy

- `config/yabm-state.json` (0600, excluded from archives) records local
  archives awaiting upload, written atomically (temp + rename).
- On startup and before each scheduled run: pending uploads are attempted
  first. After 3 consecutive failures for a given file, new backups are no
  longer blocked (no starvation); the pending entry stays visible in
  `/yabm status` and warnings are logged.
- Token expiry/revocation is reported with action: re-run `/yabm link`.

### Secrets

- `config/onedrive-token.json` and `config/yabm-state.json` are
  **auto-excluded from archives unconditionally** (never part of backups).
- `config/yabm.json` (client ID, non-secret) is included in archives; the
  client ID is a public identifier and is safe to ship.

### Catch-up

- Missed scheduled slots (server offline at the due time) trigger **one
  catch-up backup on startup**, once a player is online and the gate is
  satisfied, before resuming the normal schedule.

### Edge cases

- No players online for days → no backups (by design, per config).
- Server stops mid-upload → next start retries pending local file first.
- Disk space insufficient → skip backup, log warning (no crash).
- OneDrive full → upload session fails; local copy retained; warning logged.
- Server crash during the save-off freeze → in-memory changes since the last
  flush are lost (equivalent to a crash without a backup; acceptable).

## Testing

- Unit tests (JUnit 5): config load/save, exclude matching, retention math,
  filename/timestamp parsing, (mock) upload flow sequencing, journal
  read/write + retry-policy state transitions.
- **Disposable test server** (user-approved): a scratch Fabric 26.2 server
  at `~/yabm-test` (minimal mods, small created world, ~2 GB disk). Full
  smoke tests there:
  - install jar, config generation, `/yabm status`/`/yabm backup now`;
  - `/save-off` lock behavior on 26.2 (chunk-unload suppression verified);
  - link flow (device-code) against OneDrive app folder, upload, local
    deletion, prune to keep-N;
  - restore-by-unzip into a scratch dir and start the restored world;
  - catch-up-on-startup scenario.
- Production `~/ctslts` is used only for the final user-approved install.

## Repo and git practices

- Public repo `tester248/yabm` created via `gh` CLI.
- `main` is the trunk; work in short-lived feature branches merged via PRs
  (gh CLI), conventional commits (`feat:`, `fix:`, `docs:`, `chore:`).
- `.gitignore` for Gradle/build/IDE outputs; no generated artifacts committed.
- `LICENSE` Apache-2.0; `NOTICE` with attribution for reused SimpleBackups
  patterns; README with setup, Azure app registration guide, and usage.
- GitHub Actions: `gradle build` + tests on PR and push to main; release job
  on tags (`v0.x.y`) attaching the built jar.
- Initial commit: docs + empty scaffold only after this design is approved.

## Deliverables / size

- Mod jar `yabm-0.1.0-26.2.jar` installable on the live server.
- Estimated ~1,800–2,500 LOC (main + tests). This is a real project; plan
  will break it into ordered, verifiable steps.

## Open items for the builder

- Exact Loom/Gradle pins and the 26.2 `save`/command-dispatcher signatures at
  build time.
- Package name preference (dev.yabm vs io.github.tester248.yabm) — builder may
  pick a sensible default.
- Verify on the test server that `/save-off` suppresses chunk-unload writes
  on 26.2 (fallback: keep pre-flush + background zip with the race window).
