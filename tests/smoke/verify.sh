#!/usr/bin/env bash
# End-to-end smoke test for YABM on a disposable Fabric 26.2 server.
#
#   ./gradlew build
#   bash tests/smoke/verify.sh
#
# What it proves:
#   - the mod loads on 26.2 and commands answer;
#   - the no-player gate rejects a manual run and --force overrides it;
#   - /save-all flush + /save-off run before archiving and /save-on after;
#   - the produced zip passes unzip -t, contains world/mods/config, and never
#     contains secrets, logs or earlier backups;
#   - the archive can be restored and booted as a working server.
set -euo pipefail

SCRIPT_DIR=$(cd "$(dirname "$0")" && pwd)
REPO_ROOT=$(cd "$SCRIPT_DIR/../.." && pwd)

TEST_DIR=${YABM_TEST_DIR:-$HOME/yabm-test}
RESTORE_DIR=${YABM_RESTORE_DIR:-$HOME/yabm-test-restore}
JAVA=${JAVA:-java}
GAME_PORT=25566
RCON_PORT=25576
RCON_PASSWORD=yabmsmoke

MOD_JAR=${YABM_MOD_JAR:-}
if [[ -z "$MOD_JAR" ]]; then
    MOD_JAR=$(find "$REPO_ROOT/build/libs" -maxdepth 1 -name 'yabm-*.jar' 2>/dev/null | head -1 || true)
fi
FABRIC_SERVER_JAR=${FABRIC_SERVER_JAR:-$HOME/ctslts/fabric-server-mc.26.2-loader.0.19.5-launcher.1.1.2.jar}
FABRIC_API_JAR=${FABRIC_API_JAR:-$HOME/ctslts/mods/fabric-api-0.157.0+26.2.jar}

SERVER_PID=""
LOG=""
FAILED=0

log() { printf '\n== %s\n' "$*"; }

die() {
    echo "FAIL: $*" >&2
    FAILED=1
    if [[ -n "$LOG" && -f "$LOG" ]]; then
        echo "--- last 60 log lines ($LOG) ---" >&2
        tail -n 60 "$LOG" >&2 || true
    fi
    exit 1
}

cleanup() {
    if [[ -n "$SERVER_PID" ]] && kill -0 "$SERVER_PID" 2>/dev/null; then
        rcon stop >/dev/null 2>&1 || kill "$SERVER_PID" 2>/dev/null || true
        for _ in $(seq 1 30); do
            kill -0 "$SERVER_PID" 2>/dev/null || break
            sleep 1
        done
        kill -9 "$SERVER_PID" 2>/dev/null || true
    fi
}
trap cleanup EXIT

rcon() {
    python3 "$SCRIPT_DIR/rcon.py" --port "$RCON_PORT" --password "$RCON_PASSWORD" "$@"
}

wait_for_log() {
    local file=$1 pattern=$2 timeout=${3:-240}
    local deadline=$((SECONDS + timeout))
    while (( SECONDS < deadline )); do
        if grep -qE "$pattern" "$file" 2>/dev/null; then
            return 0
        fi
        sleep 1
    done
    die "timed out after ${timeout}s waiting for /$pattern/ in $file"
}

start_server() {
    local dir=$1 logfile=$2
    LOG=$logfile
    ( cd "$dir" && exec "$JAVA" -Xmx2G -jar "$(basename "$FABRIC_SERVER_JAR")" nogui ) \
        >"$logfile" 2>&1 &
    SERVER_PID=$!
    wait_for_log "$logfile" 'Done \(' 240
    for _ in $(seq 1 30); do
        if rcon 'yabm status' >/dev/null 2>&1; then
            return 0
        fi
        sleep 1
    done
    die "RCON did not answer after server start"
}

stop_server() {
    if [[ -n "$SERVER_PID" ]] && kill -0 "$SERVER_PID" 2>/dev/null; then
        rcon stop >/dev/null 2>&1 || true
        for _ in $(seq 1 60); do
            kill -0 "$SERVER_PID" 2>/dev/null || break
            sleep 1
        done
        SERVER_PID=""
    fi
    for _ in $(seq 1 30); do
        if ! ss -ltn 2>/dev/null | grep -q ":$GAME_PORT "; then
            return 0
        fi
        sleep 1
    done
    die "test server did not release port $GAME_PORT"
}

# ---------------------------------------------------------------- preflight --
[[ -f "$MOD_JAR" ]] || die "mod jar not found; run ./gradlew build first (looked for $REPO_ROOT/build/libs/yabm-*.jar)"
[[ -f "$FABRIC_SERVER_JAR" ]] || die "fabric server launcher not found: $FABRIC_SERVER_JAR"
[[ -f "$FABRIC_API_JAR" ]] || die "fabric-api jar not found: $FABRIC_API_JAR"
command -v unzip >/dev/null || die "unzip is required"
command -v python3 >/dev/null || die "python3 is required"

for dir in "$TEST_DIR" "$RESTORE_DIR"; do
    case "$dir" in
        ""|"/"|"$HOME") die "refusing to recreate unsafe directory: '$dir'" ;;
    esac
done

if ss -ltn 2>/dev/null | grep -q ":$GAME_PORT "; then
    die "port $GAME_PORT is already in use; stop that server first"
fi

# ------------------------------------------------------------------- layout --
log "Preparing disposable server at $TEST_DIR"
rm -rf "$TEST_DIR" "$RESTORE_DIR"
mkdir -p "$TEST_DIR/mods" "$TEST_DIR/config"
cp "$FABRIC_SERVER_JAR" "$TEST_DIR/"
cp "$FABRIC_API_JAR" "$TEST_DIR/mods/"
cp "$MOD_JAR" "$TEST_DIR/mods/"
printf 'eula=true\n' >"$TEST_DIR/eula.txt"

cat >"$TEST_DIR/server.properties" <<'EOF'
server-port=25566
online-mode=false
enable-rcon=true
rcon.port=25576
rcon.password=yabmsmoke
broadcast-rcon-to-ops=false
level-name=world
level-type=minecraft\:flat
generator-settings={}
view-distance=4
simulation-distance=4
max-players=5
spawn-protection=0
sync-chunk-writes=true
motd=YABM smoke test
EOF

cat >"$TEST_DIR/config/yabm.json" <<'EOF'
{
  "intervalMinutes": 60,
  "onlyWhenPlayersOnline": true,
  "backupDirectory": "backups",
  "excludePaths": ["backups", "logs"],
  "uploadToOnedrive": false,
  "deleteLocalAfterUpload": true,
  "keepRemoteBackups": 3,
  "compressLevel": 6,
  "onedriveClientId": ""
}
EOF

# ------------------------------------------------------------------- start --
log "Starting Fabric test server"
start_server "$TEST_DIR" "$TEST_DIR/console.log"
grep -q "YABM initialized" "$TEST_DIR/console.log" \
    || die "mod did not initialize"
for mod in "yabm" "fabric-api"; do
    grep -qE "^\s+- $mod " "$TEST_DIR/console.log" || die "mod not loaded: $mod"
done

log "Status reports config and no token"
STATUS=$(rcon 'yabm status')
echo "$STATUS"
grep -q "interval: 60m" <<<"$STATUS" || die "status missing interval"
grep -q "linked: false" <<<"$STATUS" || die "status missing link state"
grep -q "pending uploads: 0" <<<"$STATUS" || die "status missing pending count"
grep -q "remote backups:" <<<"$STATUS" || die "status missing remote count"

log "No-player gate rejects a plain run"
DENIED=$(rcon 'yabm backup now')
echo "$DENIED"
grep -qi "No players online" <<<"$DENIED" || die "--force gate message missing"
[[ ! -d "$TEST_DIR/backups" || -z "$(ls -A "$TEST_DIR/backups" 2>/dev/null)" ]] \
    || die "backup created despite player gate"

log "Forced backup runs and completes"
STARTED=$(rcon 'yabm backup now --force')
echo "$STARTED"
grep -q "Backup started" <<<"$STARTED" || die "forced backup did not start"
wait_for_log "$TEST_DIR/console.log" 'Backup complete: yabm-[0-9]+\.zip' 300

ZIP=$(find "$TEST_DIR/backups" -maxdepth 1 -name 'yabm-*.zip' | head -1)
[[ -n "$ZIP" && -f "$ZIP" ]] || die "no archive produced"
log "Archive: $ZIP ($(du -h "$ZIP" | cut -f1))"

log "Lockdown ordering: save-all -> save-off -> ... -> save-on"
OFF_LINE=$(grep -n "Automatic saving is now disabled" "$TEST_DIR/console.log" | head -1 | cut -d: -f1 || true)
ON_LINE=$(grep -n "Automatic saving is now enabled" "$TEST_DIR/console.log" | head -1 | cut -d: -f1 || true)
SAVED_LINE=$(grep -n "Saved the game" "$TEST_DIR/console.log" | head -1 | cut -d: -f1 || true)
[[ -n "$OFF_LINE" && -n "$ON_LINE" && -n "$SAVED_LINE" ]] \
    || die "expected save-all/save-off/save-on log lines"
(( SAVED_LINE < OFF_LINE && OFF_LINE < ON_LINE )) \
    || die "save commands ran out of order (saved=$SAVED_LINE off=$OFF_LINE on=$ON_LINE)"

log "Zip integrity and contents"
unzip -tq "$ZIP" >/dev/null || die "unzip -t failed"
NAMES=$(unzip -Z1 "$ZIP")
grep -qx "world/level.dat" <<<"$NAMES" || die "zip missing world/level.dat"
grep -qx "server.properties" <<<"$NAMES" || die "zip missing server.properties"
grep -q '^mods/' <<<"$NAMES" || die "zip missing mods/"
grep -q '^config/' <<<"$NAMES" || die "zip missing config/"
grep -q '^libraries/' <<<"$NAMES" || die "zip missing libraries/"
for forbidden in "config/onedrive-token.json" "config/yabm-state.json" "config/yabm-last-run"; do
    if grep -qx "$forbidden" <<<"$NAMES"; then
        die "secret/state file leaked into archive: $forbidden"
    fi
done
if grep -qE '^(logs/|backups/)' <<<"$NAMES"; then
    die "excluded directory leaked into archive"
fi

log "Restoring archive and booting it as a server"
stop_server
mkdir -p "$RESTORE_DIR"
unzip -q "$ZIP" -d "$RESTORE_DIR"

log "Restore checksum: every archive entry matches its extracted file byte-for-byte"
python3 - "$ZIP" "$RESTORE_DIR" <<'EOF'
import hashlib, pathlib, sys, zipfile

zip_path, out_dir = sys.argv[1], pathlib.Path(sys.argv[2])
problems = []
verified = 0
with zipfile.ZipFile(zip_path) as z:
    archived = set()
    for info in z.infolist():
        if info.is_dir():
            continue
        archived.add(info.filename)
        data = z.read(info.filename)
        target = out_dir / info.filename
        if not target.is_file():
            problems.append(f"missing after restore: {info.filename}")
        elif hashlib.sha256(target.read_bytes()).digest() != hashlib.sha256(data).digest():
            problems.append(f"checksum mismatch: {info.filename}")
        else:
            verified += 1
    extracted = {str(p.relative_to(out_dir)).replace('\\', '/')
                 for p in out_dir.rglob('*') if p.is_file()}
    for extra in sorted(extracted - archived)[:5]:
        problems.append(f"unexpected file after restore: {extra}")
if problems:
    print("\n".join(problems[:10]))
    sys.exit(1)
print(f"{verified} entries verified byte-for-byte (sha256)")
EOF

rm -f "$RESTORE_DIR/world/session.lock" "$RESTORE_DIR/console.log" "$RESTORE_DIR/server.pid"
start_server "$RESTORE_DIR" "$RESTORE_DIR/restore-console.log"
grep -q "YABM initialized" "$RESTORE_DIR/restore-console.log" \
    || die "restored server did not load the mod"
test -f "$RESTORE_DIR/world/level.dat" || die "restored world missing level.dat"
RESTORED_STATUS=$(rcon 'yabm status')
grep -q "pending uploads:" <<<"$RESTORED_STATUS" || die "restored server commands not working"
log "Restored server booted and answered commands"
stop_server

log "Custom naming scheme (prefix + date pattern) honored"
python3 - "$TEST_DIR/config/yabm.json" <<'EOF'
import re, sys
p = sys.argv[1]
s = open(p).read()
s = re.sub(r'"backupPrefix"\s*:\s*"[^"]*"', '"backupPrefix": "ctslts-"', s, count=1)
s = re.sub(r'"backupTimestampFormat"\s*:\s*"[^"]*"',
           '"backupTimestampFormat": "yyyyMMdd-HHmmss"', s, count=1)
if '"backupPrefix"' not in s:
    s = re.sub(r'\}\s*$',
               ',\n  "backupPrefix": "ctslts-",\n  "backupTimestampFormat": "yyyyMMdd-HHmmss"\n}\n',
               s, count=1)
open(p, "w").write(s)
print("config now has custom naming keys")
EOF
start_server "$TEST_DIR" "$TEST_DIR/console2.log"
SECOND_STARTED=$(rcon 'yabm backup now --force')
grep -q "Backup started" <<<"$SECOND_STARTED" || die "second forced backup did not start"
wait_for_log "$TEST_DIR/console2.log" 'Backup complete: ctslts-[0-9]{8}-[0-9]{6}\.zip' 300
CUSTOM_ZIP=$(find "$TEST_DIR/backups" -maxdepth 1 -name 'ctslts-*.zip' | head -1)
[[ -n "$CUSTOM_ZIP" && -f "$CUSTOM_ZIP" ]] || die "custom-named archive not produced"
unzip -tq "$CUSTOM_ZIP" >/dev/null || die "unzip -t failed on custom-named archive"
log "Custom-named archive OK: $(basename "$CUSTOM_ZIP")"
stop_server

log "SMOKE PASS"
