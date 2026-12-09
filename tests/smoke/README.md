# YABM smoke test

End-to-end verification on a disposable Fabric 26.2 server. The script is
destructive only to `$HOME/yabm-test` and `$HOME/yabm-test-restore` (or the
`YABM_TEST_DIR` / `YABM_RESTORE_DIR` overrides); it never touches
`~/ctslts`.

## What it proves

- The mod loads on 26.2 and `/yabm status` answers.
- `/yabm backup now` respects the no-player gate; `--force` overrides it.
- `/save-all flush` and `/save-off` run before archiving, `/save-on` after,
  in that order.
- The ZIP passes `unzip -t`, contains `world/`, `mods/`, `config/`,
  `libraries/` and `server.properties`, and excludes logs, earlier backups,
  the OAuth token, the pending journal and the catch-up marker.
- The ZIP can be unzipped into a fresh directory and booted as a working
  server that still answers YABM commands.

## Requirements

- JDK 25 on `PATH` (or set `JAVA`)
- `unzip`, `python3`, `ss` (iproute2), and `curl`-free operation — only
  standard tools
- Ports `25566` (game) and `25576` (RCON) free
- A built mod jar: `./gradlew build`
- A Fabric 26.2 server launcher and Fabric API jar. Defaults point at the
  copies in `~/ctslts`; override with:
  - `FABRIC_SERVER_JAR=/path/to/fabric-server-mc.26.2-loader...jar`
  - `FABRIC_API_JAR=/path/to/fabric-api-0.157.0+26.2.jar`

## Run

```bash
./gradlew build
bash tests/smoke/verify.sh
```

Useful overrides:

```bash
YABM_TEST_DIR=/tmp/yabm-test \
YABM_RESTORE_DIR=/tmp/yabm-test-restore \
YABM_MOD_JAR=/path/to/yabm-0.1.0.jar \
bash tests/smoke/verify.sh
```

Expected final line:

```
== SMOKE PASS
```

On failure the script prints the last 60 lines of the server log and stops
the test server.

## Notes

- The test config sets `uploadToOnedrive: false`, so no Azure account or
  network access to Microsoft is needed. The real device-code/upload flow is
  covered by unit tests with a fake Graph transport; `/yabm link` itself
  needs a real Azure app and is exercised manually.
- Server startup and world generation are fast because the test uses a flat
  world; a full run takes roughly 30–60 seconds.
- The ZIP includes `libraries/` and the launcher jar, which makes the archive
  larger but directly bootable — that is the point of whole-server backups.
