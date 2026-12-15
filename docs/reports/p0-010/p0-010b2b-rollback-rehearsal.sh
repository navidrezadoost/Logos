#!/usr/bin/env bash
# P0-010B2B-R2 isolated application rollback rehearsal.
#
# Runs against the isolated runtime only: database `penpot_restore` on 5544
# with migration 0159 applied (ledger 174), backend on 6070 (flag ON) and 6072
# (flag OFF), isolated Valkey and object store. It never touches the live
# services on 5433/6060/6061/3449, the live database `penpot`, or the live data
# directory under $HOME/.local/share/logos-penpot-native.
#
# Assertion handling (R1): checks run in this shell, not in a pipeline
# subshell. `pass`/`fail` append to a status file, so the final exit code
# reflects every failed assertion no matter how the run is logged. A failed
# curl, jq, psql, login or RPC is recorded as a failure; an HTTP 200 alone is
# never treated as a valid application response.
#
# Failure propagation (R2): every mode must reach its declared end marker
# (`mode_complete`) and record at least its declared minimum number of checks.
# A child function that returns nonzero without calling `fail`, a required
# command that fails, an empty or invalid response, or a failed start/stop is
# classified as a failure and makes an overall PASS impossible. Processes are
# stopped only when the current run owns them and their identity still matches
# the recorded start time and command line; a stale PID file or an unrelated
# listener is reported, never killed.
#
# Subcommands:
#   inventory          row counts and ledger for the isolated database
#   guard              resolve and validate the isolation target, then exit
#   legacy-off         legacy Team/Project/Profile RPCs on the flag-OFF build
#   org-on             create a disposable organization on the flag-ON runtime
#   org-off            confirm the Organization RPCs are denied with the flag OFF
#   old-backend        start the pre-0159 backend from 08e498ba75 against the 174 DB
#   old-smoke          run the established Workspace smoke against the old backend
#   stop-old-backend   stop the old backend left running by old-backend
#   failure            start a deliberately broken build and confirm it fails safe
#   selftest           negative self-test of the assertion harness
#   selftest-probe     internal: emit N deliberate failures (do not call directly)
#   error-selftest     negative tests for unexpected command failures
#   probe              internal: run one error-selftest case (PROBE_CASE)
#   ownership-selftest negative tests for process ownership and cleanup
#
# Exit codes: 0 pass, 1 fail, 2 blocked. Every target is overridable.
set -uo pipefail

REPO="${REPO:-/home/navidrezadoost/Documents/Github/Logos}"
ISO_STATE="${ISO_STATE:-$HOME/.local/state/logos-penpot-native/p0-010b1/iso}"
OBJ_DIR="${OBJ_DIR:-$ISO_STATE/objects}"
ORIGIN_ON="${ORIGIN_ON:-http://127.0.0.1:4477}"
ORIGIN_OFF="${ORIGIN_OFF:-http://127.0.0.1:6072}"
OLD_PORT="${OLD_PORT:-6073}"
FAIL_PORT="${FAIL_PORT:-6074}"
SMOKE_PORT="${SMOKE_PORT:-4478}"
# Ports used only by the process-ownership negative tests. They are free and
# unused by any live service; the harness binds them itself.
OWN_TEST_PORT="${OWN_TEST_PORT:-4479}"
OWN_TEST_PORT2="${OWN_TEST_PORT2:-4481}"
OWN_TEST_PORT3="${OWN_TEST_PORT3:-4482}"
PG="${PG:-postgresql://127.0.0.1:5544/penpot_restore?user=navidrezadoost}"
OUT="${OUT:-$HOME/.local/state/logos-penpot-native/evidence/p0-010b2b-r1/rollback}"
PREV_COMMIT="${PREV_COMMIT:-08e498ba75}"
IDENT_FILE="${ROLLBACK_IDENTITY_FILE:-$ISO_STATE/test-identities.env}"
# The live runtime this rehearsal must never touch.
LIVE_STATE="${LIVE_STATE:-$HOME/.local/share/logos-penpot-native}"
LIVE_PG_DB="${LIVE_PG_DB:-penpot}"
ISO_PG_PORT="${ISO_PG_PORT:-5544}"
ISO_PG_DB="${ISO_PG_DB:-penpot_restore}"
LIVE_PORTS="${LIVE_PORTS:-5433 6060 6061 3449}"
export JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-27-openjdk}"
export PATH="$JAVA_HOME/bin:$PATH"

mkdir -p "$OUT"
STAMP="${STAMP:-$(date +%s)}"

blocked() { echo "BLOCKED: $*" >&2; exit 2; }

SESS=""
prepare_session_dir() {
  [ -n "$SESS" ] && return 0
  SESS="$(mktemp -d "${TMPDIR:-/tmp}/p0-010b2b-r1.XXXXXX")" || blocked "cannot create a private session directory"
  chmod 700 "$SESS"
}
prepare_session_dir
# Status files live in the private session dir, so a child invocation can never
# truncate or overwrite the parent's record of failures.
PASSFILE="$SESS/.passes"; FAILFILE="$SESS/.failures"
: > "$PASSFILE"; : > "$FAILFILE"
# Process ownership records for this run's own children. They persist in the
# evidence directory so a later invocation can stop a process an earlier one
# started, but a record is only trusted when the live PID still matches its
# recorded start time and command line.
OWNED_DIR="$OUT/owned"
mkdir -p "$OWNED_DIR"; chmod 700 "$OWNED_DIR"
# A mode must reach its end marker and record at least this many checks before
# the run can pass. Every mode overrides these.
MODE_OK=0
MODE_MIN_CHECKS=1
MODE_NAME=""

mode_complete() { MODE_OK=1; }

pass() { printf 'PASS  %s\n' "$*"; printf '%s\n' "$*" >> "$PASSFILE"; }
fail() { printf 'FAIL  %s\n' "$*"; printf '%s\n' "$*" >> "$FAILFILE"; }
cleanup_session() {
  [ -n "$SESS" ] && [ -d "$SESS" ] || return 0
  python3 -c 'import shutil,sys; shutil.rmtree(sys.argv[1], ignore_errors=True)' "$SESS" 2>/dev/null || true
}
trap cleanup_session EXIT
trap 'cleanup_session; exit 130' INT
trap 'cleanup_session; exit 143' TERM

psql_iso() { psql "$PG" -Atc "$1"; }

port_of_url() { printf '%s' "$1" | sed -E 's#^[a-zA-Z]+://[^:/]+:([0-9]+).*#\1#'; }
is_live_port() { case " $LIVE_PORTS " in *" $1 "*) return 0 ;; *) return 1 ;; esac; }

# --- isolation guard --------------------------------------------------------
# Resolve the real target from the server and the filesystem, never from the
# configurable defaults alone, and reject anything ambiguous or live.
guard_isolation() {
  command -v psql >/dev/null || blocked "psql not found"
  [ -n "${PG:-}" ] || blocked "no PostgreSQL target configured"
  local db dir port obj_real live_real p
  db="$(psql "$PG" -Atc 'select current_database()' 2>/dev/null)" \
    || blocked "cannot reach the PostgreSQL target: $PG"
  [ "$db" = "$ISO_PG_DB" ] || blocked "target database is '$db', not '$ISO_PG_DB'"
  [ "$db" != "$LIVE_PG_DB" ] || blocked "refusing the live database '$db'"
  port="$(psql "$PG" -Atc "select current_setting('port')" 2>/dev/null)" \
    || blocked "cannot read the PostgreSQL server port"
  [ "$port" = "$ISO_PG_PORT" ] || blocked "isolated PostgreSQL must listen on $ISO_PG_PORT, got '$port'"
  dir="$(psql "$PG" -Atc "select current_setting('data_directory')" 2>/dev/null)" \
    || blocked "cannot read the PostgreSQL data directory"
  case "$dir" in
    "$LIVE_STATE"|"$LIVE_STATE"/*) blocked "data directory is the live runtime: $dir" ;;
    "$HOME/.local/state/logos-penpot-native"/*) : ;;
    *) blocked "data directory is not under the isolated state root: $dir" ;;
  esac
  [ "$(realpath -m "$dir")" = "$dir" ] || blocked "data directory is a symlink or alias: $dir"
  [ -d "$OBJ_DIR" ] || blocked "isolated object store not found: $OBJ_DIR"
  [ -L "$OBJ_DIR" ] && blocked "isolated object store is a symlink: $OBJ_DIR"
  obj_real="$(realpath -m "$OBJ_DIR")"
  live_real="$(realpath -m "$LIVE_STATE")"
  [ "$obj_real" != "$OBJ_DIR" ] && blocked "isolated object store is a symlink or alias: $OBJ_DIR"
  case "$obj_real" in
    "$live_real"|"$live_real"/*) blocked "object store is inside the live runtime: $obj_real" ;;
    "$HOME/.local/state/logos-penpot-native"/*) : ;;
    *) blocked "object store is not under the isolated state root: $obj_real" ;;
  esac
  for p in "$(port_of_url "$ORIGIN_ON")" "$(port_of_url "$ORIGIN_OFF")" \
    "$OLD_PORT" "$FAIL_PORT" "$SMOKE_PORT" \
    "$OWN_TEST_PORT" "$OWN_TEST_PORT2" "$OWN_TEST_PORT3"; do
    case "$p" in
      ''|*[!0-9]*) blocked "configured port '$p' is not a numeric TCP port" ;;
    esac
    is_live_port "$p" && blocked "configured port '$p' is a live service port"
  done
  printf 'isolation OK: db=%s port=%s data_directory=%s objects=%s\n' "$db" "$port" "$dir" "$obj_real"
}

# --- credentials ------------------------------------------------------------
# Test credentials never live in this tracked script. They are read from a
# protected identity file: regular file, owned by the current user, mode 600
# or 400, outside the repository.
load_identity() {
  [ -f "$IDENT_FILE" ] || blocked "identity file not found: $IDENT_FILE"
  [ -L "$IDENT_FILE" ] && blocked "identity file is a symlink: $IDENT_FILE"
  local owner mode
  owner="$(stat -c '%u' "$IDENT_FILE")"
  mode="$(stat -c '%a' "$IDENT_FILE")"
  [ "$owner" = "$(id -u)" ] || blocked "identity file is not owned by the current user: $IDENT_FILE"
  case "$mode" in 600|400) : ;; *) blocked "identity file must be mode 600 or 400, got $mode: $IDENT_FILE" ;; esac
  # shellcheck disable=SC1090
  . "$IDENT_FILE"
  [ -n "${ROLLBACK_EMAIL:-}" ] || blocked "identity file does not define ROLLBACK_EMAIL"
  [ -n "${ROLLBACK_PASSWORD:-}" ] || blocked "identity file does not define ROLLBACK_PASSWORD"
  USER_EMAIL="$ROLLBACK_EMAIL"
  USER_PASS="$ROLLBACK_PASSWORD"
}

# --- HTTP helpers -----------------------------------------------------------
rpc() { # ORIGIN CMD JAR BODYFILE JSON -> http status
  local o="$1" c="$2" jar="$3" body="$4" data="$5" args
  args=(-s -o "$body" -w '%{http_code}' -X POST "$o/api/rpc/command/$c"
        -H 'content-type: application/json' -H 'accept: application/json')
  [ -n "$jar" ] && args+=(-b "$jar")
  curl "${args[@]}" --data "$data"
}

login() { # ORIGIN JAR [EMAIL PASSWORD] -> http status ; the password never enters argv
  local o="$1" jar="$2" email="${3:-$USER_EMAIL}" password="${4:-$USER_PASS}" payload tag
  prepare_session_dir
  tag="$(printf '%s' "$o" | tr -c 'a-zA-Z0-9' '_')"
  payload="$(E="$email" P="$password" python3 -c \
    'import json,os;print(json.dumps({"email":os.environ["E"],"password":os.environ["P"]}))')" \
    || { printf '000'; return 0; }
  printf '%s' "$payload" | curl -s -o "$SESS/login-$tag.json" -w '%{http_code}' \
    -c "$jar" -X POST "$o/api/rpc/command/login-with-password" \
    -H 'content-type: application/json' -H 'accept: application/json' --data-binary @-
}

expect_status() { # LABEL EXPECTED ACTUAL
  if [ "$2" = "$3" ]; then pass "$1 (HTTP $3)"; else fail "$1: expected HTTP $2, got '$3'"; fi
}

expect_code() { # LABEL EXPECTED BODYFILE
  local got
  got="$(jq -r '.code // "none"' "$3" 2>/dev/null)" || got="jq-error"
  if [ "$2" = "$got" ]; then pass "$1 (code=$got)"; else fail "$1: expected code=$2, got '$got'"; fi
}

expect_uuid() { # LABEL VALUE
  if printf '%s' "$2" | grep -Eq '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'; then
    pass "$1 ($2)"
  else
    fail "$1: '$2' is not a UUID"
  fi
}

expect_contains() { # LABEL HAYSTACKFILE NEEDLE
  if grep -qF -- "$3" "$2"; then pass "$1"; else fail "$1: '$3' not found in $2"; fi
}

port_open() { ( exec 3<>"/dev/tcp/127.0.0.1/$1" ) 2>/dev/null; }

wait_http() { # PORT SECONDS
  local i=0
  while [ "$i" -lt "$2" ]; do
    if curl -s -o /dev/null -m 2 "http://127.0.0.1:$1/api/rpc/command/get-profile"; then return 0; fi
    sleep 2; i=$((i+2))
  done
  return 1
}

# The only helper that wraps a child function: a nonzero result that no other
# check classified is recorded as a failure. There is deliberately no unchecked
# variant, so no code path can swallow a child's exit status.
run_logged_checked() { # LOGFILE FUNC [args...]
  local log="$1"; shift
  "$@" > "$log" 2>&1
  local rc=$?
  cat -- "$log"
  if [ "$rc" != 0 ]; then
    fail "child blocked/failed with $rc and no explicit classification: $*"
  fi
  return 0
}

# A required command must succeed; a nonzero result is a failure, not noise.
require_success() { # LABEL CMD...
  local label="$1"; shift
  if "$@" >/dev/null 2>&1; then
    pass "required command succeeded: $label"
  else
    fail "required command failed ($?): $label"
  fi
}

# An API response must be non-empty and parse as JSON, optionally matching JQ.
expect_json() { # LABEL BODYFILE [JQ_EXPR]
  local label="$1" body="$2" expr="${3:-}"
  if [ ! -s "$body" ]; then fail "$label: response body is empty"; return 0; fi
  if ! jq -e . "$body" >/dev/null 2>&1; then fail "$label: response body is not valid JSON"; return 0; fi
  if [ -n "$expr" ] && ! jq -e "$expr" "$body" >/dev/null 2>&1; then
    fail "$label: response does not satisfy '$expr'"; return 0
  fi
  pass "$label: valid JSON response"
}

# --- process identity and ownership -----------------------------------------
# A process is identified by pid, start time (which guards against pid reuse)
# and process-group id. Ownership is claimed only for a process this run
# launched: a listener is accepted when it is that exact process, a member of
# the group this run created for it, or a descendant of it. A port number and a
# command-line substring are never enough on their own, so a process that takes
# the port between the preflight check and the bind is reported and left alone.
proc_state() { proc_stat_rest "$1" | awk '{print $1}'; }
proc_alive() { [ -n "${1:-}" ] && [ -d "/proc/$1" ] && [ "$(proc_state "$1")" != Z ]; }
# /proc/<pid>/stat after "pid (comm) ": $1 state, $2 ppid, $3 pgrp, … $20
# starttime. comm may contain spaces and parentheses, so strip through the last
# ")" before splitting the numeric fields.
proc_stat_rest() { sed -E 's/^[0-9]+ \(.*\) //' "/proc/$1/stat" 2>/dev/null; }
proc_starttime() { proc_stat_rest "$1" | awk '{print $20}'; }
proc_ppid() { proc_stat_rest "$1" | awk '{print $2}'; }
proc_pgid() { proc_stat_rest "$1" | awk '{print $3}'; }
proc_cmdline() { tr '\0' ' ' < "/proc/$1/cmdline" 2>/dev/null; }

# True when PID is ANCESTOR or descends from it through the parent chain.
proc_is_descendant() { # PID ANCESTOR
  local cur="$1" anc="$2" i=0
  while [ -n "$cur" ] && [ "$cur" != 0 ] && [ "$cur" != 1 ] && [ "$i" -lt 64 ]; do
    [ "$cur" = "$anc" ] && return 0
    cur="$(proc_ppid "$cur")"
    i=$((i+1))
  done
  [ -n "$cur" ] && [ "$cur" = "$anc" ]
}

# Every pid currently in process group PGID, one per line.
pgid_members() { # PGID
  local p
  for p in /proc/[0-9]*; do
    [ "$(proc_pgid "${p##*/}")" = "$1" ] && printf '%s\n' "${p##*/}"
  done
  return 0
}

listener_pids() { # PORT -> one pid per line
  ss -ltnpH "sport = :$1" 2>/dev/null \
    | sed -n 's/.*pid=\([0-9]\+\).*/\1/p' | sort -u
}
listener_pid() { listener_pids "$1" | head -1; }

# Record pid, start time, process group and signature. The record is the only
# proof of ownership this harness accepts; it is written at launch time, before
# the child can bind anything.
own_record() { # NAME PID SIG
  local pid="${2:-}" start pgid
  [ -n "$pid" ] || return 1
  start="$(proc_starttime "$pid")"
  pgid="$(proc_pgid "$pid")"
  [ -n "$start" ] || return 1
  printf '%s %s %s %s\n' "$pid" "$start" "${pgid:-0}" "${3:-}" > "$OWNED_DIR/$1.rec"
}

# Read a record into OWN_PID / OWN_START / OWN_PGID / OWN_SIG. A three-field
# record from an older revision has no group identity and can never authorize a
# group signal.
own_read() { # NAME
  local rec="$OWNED_DIR/$1.rec" n
  [ -f "$rec" ] || return 1
  n="$(awk '{print NF}' "$rec")"
  OWN_PID=""; OWN_START=""; OWN_PGID=""; OWN_SIG=""
  case "$n" in
    4) read -r OWN_PID OWN_START OWN_PGID OWN_SIG < "$rec" ;;
    3) read -r OWN_PID OWN_START OWN_SIG < "$rec" ;;
    *) return 1 ;;
  esac
  [ -n "$OWN_PID" ]
}

own_clear() { python3 -c 'import os,sys; os.path.exists(sys.argv[1]) and os.remove(sys.argv[1])' "$OWNED_DIR/$1.rec" 2>/dev/null || true; }

# Launch CMD in a new process group. The `setsid` child records its own PID,
# start time and group before exec replaces it with CMD, so the parent never
# has to infer launch identity from a later /proc sample. The PID and process
# start time remain stable across exec. Prints the recorded pid.
launch_owned() { # NAME PIDFILE SIG CMD...
  local name="$1" pidfile="$2" sig="$3"; shift 3
  local i=0 pid rec="$OWNED_DIR/$name.rec"
  python3 -c 'import os,sys; [os.path.exists(p) and os.remove(p) for p in sys.argv[1:]]' "$pidfile" "$rec"
  setsid python3 -c '
import os, sys
pidfile, record, signature = sys.argv[1:4]
pid = os.getpid()
with open(f"/proc/{pid}/stat", encoding="ascii") as f:
    stat = f.read()
rest = stat.rsplit(")", 1)[1].split()
start = rest[19]
pgid = os.getpgrp()
if pgid != pid:
    raise SystemExit("setsid child is not its process-group leader")
for path, data in ((record, f"{pid} {start} {pgid} {signature}\n"),
                   (pidfile, f"{pid}\n")):
    tmp = path + ".tmp." + str(pid)
    with open(tmp, "x", encoding="ascii") as f:
        f.write(data)
        f.flush()
        os.fsync(f.fileno())
    os.replace(tmp, path)
os.execvp(sys.argv[4], sys.argv[4:])
' "$pidfile" "$rec" "$sig" "$@" &
  while [ "$i" -lt 100 ]; do
    if [ -s "$pidfile" ] && [ -s "$rec" ]; then
      pid="$(head -1 "$pidfile")"
      if [ -n "$pid" ] && own_read "$name" \
         && [ "$OWN_PID" = "$pid" ] && [ "$OWN_PGID" = "$pid" ] \
         && proc_alive "$pid" && [ "$(proc_starttime "$pid")" = "$OWN_START" ] \
         && [ "$(proc_pgid "$pid")" = "$OWN_PGID" ]; then
        printf '%s\n' "$pid"
        return 0
      fi
    fi
    sleep 0.1; i=$((i+1))
  done
  fail "launch_owned '$name': the launched process never reported a usable pid"
  return 1
}

# Is PID attributable to the launch recorded as REC_PID/REC_START/REC_PGID?
listener_owned_by() { # PID REC_PID REC_START REC_PGID SIG
  local pid="$1" rpid="$2" rstart="$3" rpgid="$4" sig="$5" pgid
  [ -n "$pid" ] && proc_alive "$pid" || return 1
  [ -n "$sig" ] && ! proc_cmdline "$pid" | grep -qF -- "$sig" && return 1
  # 1. the launched process itself, proving it was not replaced by a new one
  if [ "$pid" = "$rpid" ] && [ "$(proc_starttime "$pid")" = "$rstart" ]; then
    return 0
  fi
  # 2. a member of the group this run created, which must not be our own group
  pgid="$(proc_pgid "$pid")"
  if [ -n "$rpgid" ] && [ "$rpgid" != 0 ] && [ "$pgid" = "$rpgid" ] \
     && [ "$rpgid" != "$(proc_pgid $$)" ]; then
    return 0
  fi
  # 3. a descendant of the launched process, which must still be the same one
  if proc_alive "$rpid" && [ "$(proc_starttime "$rpid")" = "$rstart" ] \
     && proc_is_descendant "$pid" "$rpid"; then
    return 0
  fi
  return 1
}

# Wait for the listener on PORT and prove it belongs to the recorded launch.
# Fails closed: an unattributable listener is reported and no signal is sent.
own_listener() { # NAME PORT SIG
  local n="$1" p="$2" sig="$3" i=0 pids pid ok
  if ! own_read "$n"; then
    fail "own_listener '$n': no ownership record; cannot attribute a listener on port $p"
    return 1
  fi
  while [ "$i" -lt 60 ]; do
    pids="$(listener_pids "$p")"
    if [ -n "$pids" ]; then
      ok=1
      for pid in $pids; do
        listener_owned_by "$pid" "$OWN_PID" "$OWN_START" "$OWN_PGID" "$sig" || ok=0
      done
      if [ "$ok" = 1 ]; then return 0; fi
      fail "own_listener '$n': listener on port $p (pid $(printf '%s' "$pids" | tr '\n' ' ')) is not attributable to the launched process (pid $OWN_PID, group ${OWN_PGID:-unknown}); refusing to claim ownership and sending no signal"
      return 1
    fi
    if ! proc_alive "$OWN_PID" || [ "$(proc_starttime "$OWN_PID")" != "$OWN_START" ]; then
      fail "own_listener '$n': the launched process (pid $OWN_PID) exited before binding port $p"
      return 1
    fi
    sleep 1; i=$((i+1))
  done
  fail "own_listener '$n': nothing bound port $p within 60s (launched pid $OWN_PID)"
  return 1
}

# Stop only a process this run started, after re-verifying pid, start time,
# command line and — for a group signal — the process group. A stale record, a
# reused pid, a foreign group or an unattributable listener is reported and
# never signalled.
stop_owned() { # NAME PORT ["process group"]
  local name="$1" port="${2:-}" group="${3:-}"
  local pid start pgid sig now live_pgid own_pgid
  if ! own_read "$name"; then
    fail "no ownership record for '$name'; refusing to stop anything"; return 0
  fi
  pid="$OWN_PID"; start="$OWN_START"; pgid="$OWN_PGID"; sig="$OWN_SIG"
  own_pgid="$(proc_pgid $$)"
  if ! proc_alive "$pid"; then
    own_clear "$name"
    if [ -n "$port" ] && port_open "$port"; then
      fail "'$name' recorded pid $pid is gone but port $port is still held by another process; not killing it"
    elif [ -n "$pgid" ] && [ "$pgid" != 0 ] && [ -n "$(pgid_members "$pgid")" ]; then
      fail "'$name' recorded pid $pid is gone but process group $pgid still has members; not signalling"
    else
      pass "'$name' (pid $pid) already stopped"
    fi
    return 0
  fi
  now="$(proc_starttime "$pid")"
  if [ "$now" != "$start" ]; then
    fail "refusing to stop '$name': pid $pid was reused (start-time $now != recorded $start)"
    return 0
  fi
  if [ -n "$sig" ] && ! proc_cmdline "$pid" | grep -qF -- "$sig"; then
    fail "refusing to stop '$name': pid $pid does not match identity '$sig'"
    return 0
  fi
  if [ "$group" = "group" ]; then
    live_pgid="$(proc_pgid "$pid")"
    if [ -z "$pgid" ] || [ "$pgid" = 0 ]; then
      fail "refusing group stop of '$name': the record has no process-group identity"
      return 0
    fi
    if [ "$live_pgid" != "$pgid" ]; then
      fail "refusing group stop of '$name': pid $pid is in group $live_pgid but the record says $pgid"
      return 0
    fi
    if [ "$pgid" = "$own_pgid" ]; then
      fail "refusing group stop of '$name': recorded group $pgid is the harness's own group"
      return 0
    fi
    kill -TERM "-$pgid" 2>/dev/null || true
  else
    kill -TERM "$pid" 2>/dev/null || true
  fi
  sleep 3
  if [ "$group" = "group" ]; then
    # The group id cannot be reused while it still has members, and it was
    # verified above, so signalling it again is safe.
    if [ -n "$(pgid_members "$pgid")" ]; then kill -KILL "-$pgid" 2>/dev/null || true; fi
  elif proc_alive "$pid" && [ "$(proc_starttime "$pid")" = "$start" ]; then
    kill -KILL "$pid" 2>/dev/null || true
  fi
  own_clear "$name"
  if [ -n "$port" ] && port_open "$port"; then
    fail "'$name' stopped but port $port is still held by an unrelated process"
  else
    pass "'$name' stopped (pid $pid, identity verified)"
  fi
}

# When this run finishes with an idle port, the port must really be free.
require_idle_port() { # LABEL PORT
  if port_open "$2"; then
    fail "$1: port $2 is already in use; refusing to start (not killing the other process)"
    return 1
  fi
  pass "$1: port $2 is free"
  return 0
}

# --- modes ------------------------------------------------------------------
mode_inventory() { # LABEL
  MODE_NAME="inventory"; MODE_MIN_CHECKS=2
  local label="${1:-snapshot}"
  local out="$OUT/inventory-$label.txt"
  {
    echo "ledger=$(psql_iso 'select count(*) from migrations')"
    echo "org_tables=$(psql_iso "select count(*) from information_schema.tables where table_name like 'logos_organization%'")"
    echo "organizations=$(psql_iso 'select count(*) from logos_organization')"
    echo "org_members=$(psql_iso 'select count(*) from logos_organization_member')"
    echo "teams=$(psql_iso 'select count(*) from team')"
    echo "projects=$(psql_iso 'select count(*) from project')"
    echo "files=$(psql_iso 'select count(*) from file')"
    echo "profiles=$(psql_iso 'select count(*) from profile')"
    echo "file_data=$(psql_iso 'select count(*) from file_data')"
    echo "storage_objects=$(psql_iso 'select count(*) from storage_object')"
  } > "$out"
  cat -- "$out"
  pass "inventory '$label' recorded to $out"
  if grep -qE '^ledger=[0-9]+$' "$out"; then
    pass "inventory '$label' read the migration ledger"
  else
    fail "inventory '$label' could not read the migration ledger"
  fi
  mode_complete
}

mode_guard() {
  MODE_NAME="guard"; MODE_MIN_CHECKS=1
  guard_isolation
  pass "isolation guard accepted the isolated target"
  mode_complete
}

guard_selftest_case() { # LABEL ENVASSIGN...
  local label="$1"; shift
  local tag log
  tag="$(printf '%s' "$label" | tr -c 'a-zA-Z0-9' '_')"
  log="$OUT/guard-selftest-$tag.log"
  env "$@" bash "$0" guard > "$log" 2>&1
  local rc=$?
  if [ "$rc" != 0 ]; then pass "guard rejects $label (rc=$rc)"; else fail "guard accepted $label"; fi
  if grep -q "isolation OK" "$log"; then fail "guard printed 'isolation OK' for $label"; else pass "guard printed no 'isolation OK' for $label"; fi
}

mode_guard_selftest() {
  MODE_NAME="guard-selftest"; MODE_MIN_CHECKS=10
  echo "== negative isolation tests: misconfigured targets must be rejected before any write =="
  guard_selftest_case "live database" PG="postgresql://127.0.0.1:5433/penpot?user=penpot"
  guard_selftest_case "wrong PostgreSQL port" PG="postgresql://127.0.0.1:5546/penpot_restore?user=navidrezadoost"
  guard_selftest_case "live backend port as origin" ORIGIN_ON="http://127.0.0.1:6060"
  guard_selftest_case "live object-store path" OBJ_DIR="$LIVE_STATE/assets"
  local link="$OUT/live-objects-alias"
  python3 -c 'import os,sys; os.path.islink(sys.argv[1]) and os.remove(sys.argv[1])' "$link" 2>/dev/null || true
  ln -s "$LIVE_STATE" "$link"
  guard_selftest_case "object-store symlink to the live runtime" OBJ_DIR="$link"
  python3 -c 'import os,sys; os.path.islink(sys.argv[1]) and os.remove(sys.argv[1])' "$link" 2>/dev/null || true
  mode_complete
}

mode_legacy_off() {
  MODE_NAME="legacy-off"; MODE_MIN_CHECKS=11
  local jar="$SESS/jar-off.txt" s teamid before after
  echo "== legacy flows on flag-OFF build ($ORIGIN_OFF), ledger $(psql_iso 'select count(*) from migrations') =="
  s="$(login "$ORIGIN_OFF" "$jar")"; expect_status "login flag-OFF" 200 "$s"
  s="$(rpc "$ORIGIN_OFF" get-profile "$jar" "$OUT/off-profile.json" '{}')"; expect_status "get-profile" 200 "$s"
  s="$(rpc "$ORIGIN_OFF" get-teams "$jar" "$OUT/off-teams.json" '{}')"; expect_status "get-teams" 200 "$s"
  if [ "$s" = 200 ]; then expect_json "get-teams body" "$OUT/off-teams.json" 'type=="array"'; fi
  teamid="$(psql_iso "select team_id from team_profile_rel r join profile p on p.id=r.profile_id where p.email='$USER_EMAIL' limit 1")"
  echo "team=$teamid"
  if [ -n "$teamid" ]; then
    s="$(rpc "$ORIGIN_OFF" get-projects "$jar" "$OUT/off-projects.json" "$(jq -cn --arg t "$teamid" '{"team-id":$t}')")"
    expect_status "get-projects" 200 "$s"
    if [ "$s" = 200 ]; then expect_json "get-projects body" "$OUT/off-projects.json" 'type=="array"'; fi
  else
    fail "no team found for $USER_EMAIL in the isolated database"
  fi
  before="$(psql_iso 'select count(*) from logos_organization')"
  s="$(rpc "$ORIGIN_OFF" get-logos-organizations "$jar" "$OUT/off-orgs.json" '{}')"
  expect_status "get-logos-organizations denied with flag OFF" 400 "$s"
  expect_code "get-logos-organizations is feature-disabled" feature-disabled "$OUT/off-orgs.json"
  s="$(rpc "$ORIGIN_OFF" create-logos-organization "$jar" "$OUT/off-create.json" "$(jq -cn --arg n "OFF-$STAMP" '{name:$n}')")"
  expect_status "create-logos-organization denied with flag OFF" 400 "$s"
  expect_code "create-logos-organization is feature-disabled" feature-disabled "$OUT/off-create.json"
  after="$(psql_iso 'select count(*) from logos_organization')"
  if [ "$before" = "$after" ]; then pass "flag OFF created no organization row (orgs=$after)"; else fail "flag OFF changed org rows: $before -> $after"; fi
  mode_complete
}

mode_org_on() {
  MODE_NAME="org-on"; MODE_MIN_CHECKS=7
  local name="B2B-R1-ORG-$STAMP" jar="$SESS/jar-on.txt" s org_id row members dups
  echo "== organization create on flag-ON runtime ($ORIGIN_ON) =="
  echo "name=$name"
  s="$(login "$ORIGIN_ON" "$jar")"; expect_status "login flag-ON" 200 "$s"
  s="$(rpc "$ORIGIN_ON" create-logos-organization "$jar" "$OUT/on-create.json" "$(jq -cn --arg n "$name" '{name:$n}')")"
  expect_status "create-logos-organization" 200 "$s"
  org_id="$(jq -r '.id // empty' "$OUT/on-create.json" 2>/dev/null)" || org_id=""
  echo "created_id=$org_id"
  expect_uuid "created organization UUID" "$org_id"
  if [ -n "$org_id" ]; then
    row="$(psql_iso "select name from logos_organization where id='$org_id'")"
    if [ "$row" = "$name" ]; then pass "persisted with the exact name ($row)"; else fail "persisted name mismatch: '$row' (expected '$name')"; fi
    members="$(psql_iso "select count(*) from logos_organization_member where organization_id='$org_id' and role='organization-owner' and membership_status='active'")"
    if [ "$members" = "1" ]; then pass "exactly one active organization-owner membership"; else fail "expected 1 active organization-owner membership, got '$members'"; fi
    dups="$(psql_iso "select count(*) from logos_organization_member where organization_id='$org_id'")"
    echo "member_rows=$dups"
  fi
  s="$(rpc "$ORIGIN_ON" get-logos-organizations "$jar" "$OUT/on-list.json" '{}')"
  expect_status "get-logos-organizations" 200 "$s"
  if [ "$s" = 200 ]; then expect_json "get-logos-organizations body" "$OUT/on-list.json" 'type=="array"'; fi
  if [ -n "$org_id" ]; then expect_contains "list includes the created organization" "$OUT/on-list.json" "$org_id"; fi
  mode_complete
}

mode_org_off() {
  MODE_NAME="org-off"; MODE_MIN_CHECKS=7
  local jar="$SESS/jar-off2.txt" s before after
  before="$(psql_iso 'select count(*) from logos_organization')"
  echo "== flag turned back OFF ($ORIGIN_OFF); existing organizations preserved =="
  s="$(login "$ORIGIN_OFF" "$jar")"; expect_status "login flag-OFF again" 200 "$s"
  s="$(rpc "$ORIGIN_OFF" get-teams "$jar" "$OUT/off2-teams.json" '{}')"; expect_status "legacy get-teams still works" 200 "$s"
  s="$(rpc "$ORIGIN_OFF" get-logos-organizations "$jar" "$OUT/off2-orgs.json" '{}')"
  expect_status "get-logos-organizations denied again" 400 "$s"
  expect_code "get-logos-organizations is feature-disabled" feature-disabled "$OUT/off2-orgs.json"
  s="$(rpc "$ORIGIN_OFF" create-logos-organization "$jar" "$OUT/off2-create.json" "$(jq -cn --arg n "OFF2-$STAMP" '{name:$n}')")"
  expect_status "create-logos-organization denied again" 400 "$s"
  expect_code "create-logos-organization is feature-disabled" feature-disabled "$OUT/off2-create.json"
  after="$(psql_iso 'select count(*) from logos_organization')"
  if [ "$before" = "$after" ]; then pass "existing organization rows preserved (orgs=$after)"; else fail "organization rows changed: $before -> $after"; fi
  mode_complete
}

write_old_backend_launcher() { # writes $OUT/old-backend-launch.sh
  local script="$OUT/old-backend-launch.sh"
  cat > "$script" <<'LAUNCH_EOF'
#!/usr/bin/env bash
set -uo pipefail
cd "$LB_PREV/backend" || exit 2
export PENPOT_FLAGS= PENPOT_NREPL_SERVER_PORT= PENPOT_HTTP_SERVER_PORT=
source ./scripts/_env
export PENPOT_HTTP_SERVER_HOST=127.0.0.1
export PENPOT_HTTP_SERVER_PORT="$LB_PORT"
export PENPOT_PUBLIC_URI="$LB_ORIGIN"
export PENPOT_DATABASE_URI="postgresql://127.0.0.1:$LB_PG_PORT/$LB_PG_DB"
export PENPOT_DATABASE_USERNAME=navidrezadoost PENPOT_DATABASE_PASSWORD=
export PENPOT_REDIS_URI=redis://127.0.0.1:6381/3
export PENPOT_OBJECTS_STORAGE_BACKEND=fs
export PENPOT_OBJECTS_STORAGE_FS_DIRECTORY="$LB_OBJ"
KEEP_FLAGS="$(printf '%s\n' $PENPOT_FLAGS | grep -vE '^(enable-backend-worker|enable-smtp|enable-prepl-server|enable-urepl-server|enable-nrepl-server|enable-auto-file-snapshot|enable-access-tokens|enable-webhooks)$' | tr '\n' ' ')"
export PENPOT_FLAGS="$KEEP_FLAGS enable-registration disable-admin-console"
export JAVA_HOME="$LB_JAVA" PATH="$LB_JAVA/bin:$PATH"
exec clojure -M:dev -m app.main
LAUNCH_EOF
  chmod 700 "$script"
}

start_old_backend() {
  local prev="$OUT/previous"
  # The tree must hold both modules; a partial export (an interrupted run)
  # looks complete to a `backend`-only check, so require both and publish the
  # export atomically.
  if [ ! -d "$prev/backend" ] || [ ! -d "$prev/common" ]; then
    local tmp="$prev.tmp.$$"
    python3 -c 'import shutil,sys; shutil.rmtree(sys.argv[1], ignore_errors=True)' "$tmp"
    mkdir -p "$tmp"
    if ! git -C "$REPO" archive "$PREV_COMMIT" backend common | tar -C "$tmp" -xf -; then
      fail "git archive/tar extraction of $PREV_COMMIT failed; cannot build the rollback backend"
      return 1
    fi
    if [ ! -d "$tmp/backend" ] || [ ! -d "$tmp/common" ]; then
      fail "exported tree is missing backend/ or common/ after git archive $PREV_COMMIT"
      return 1
    fi
    python3 -c 'import os,shutil,sys; shutil.rmtree(sys.argv[2], ignore_errors=True); os.rename(sys.argv[1], sys.argv[2])' "$tmp" "$prev" \
      || { fail "cannot publish the exported tree to $prev"; return 1; }
  fi
  if port_open "$OLD_PORT"; then
    fail "port $OLD_PORT is already in use; refusing to start the previous backend"
    return 1
  fi
  write_old_backend_launcher
  # The identity is recorded at launch time, in its own process group, before
  # the JVM can bind the port.
  OLD_PID=""
  if ! LB_PREV="$prev" LB_PORT="$OLD_PORT" LB_ORIGIN="$ORIGIN_ON" \
       LB_PG_PORT="$ISO_PG_PORT" LB_PG_DB="$ISO_PG_DB" LB_OBJ="$OBJ_DIR" \
       LB_JAVA="$JAVA_HOME" \
       launch_owned old-backend "$OUT/old-backend.pid" "app.main" \
       bash "$OUT/old-backend-launch.sh" > "$OUT/old-backend.log" 2>&1; then
    cat -- "$OUT/old-backend.log"
    return 1
  fi
  OLD_PID="$(head -1 "$OUT/old-backend.pid")"
  return 0
}

mode_old_backend() {
  MODE_NAME="old-backend"; MODE_MIN_CHECKS=9
  if port_open "$OLD_PORT"; then
    fail "port $OLD_PORT is already in use by another process; refusing to start and never killing it"
    return 0
  fi
  pass "port $OLD_PORT is free before startup"
  if ! start_old_backend; then
    return 0
  fi
  local before_files
  before_files="$(psql_iso 'select count(*) from file')"
  run_logged_checked "$OUT/old-backend.txt" old_backend_checks
  echo "file_count_before=$before_files after=$(psql_iso 'select count(*) from file')"
  if [ "${KEEP_OLD_BACKEND:-0}" = 1 ]; then
    echo "old backend left running on $OLD_PORT (pid $OLD_PID); stop with: $0 stop-old-backend"
  else
    stop_old_backend_process
  fi
  mode_complete
}

old_backend_checks() {
  local s ledger
  echo "== previous backend artifact ($PREV_COMMIT) against the 174 DB on $OLD_PORT =="
  if ! wait_http "$OLD_PORT" 180; then
    fail "previous backend did not start within 180s"
    return 0
  fi
  pass "previous backend started and answers HTTP"
  if own_listener old-backend "$OLD_PORT" "app.main"; then
    pass "recorded ownership of the previous backend listener"
  fi
  ledger="$(psql_iso 'select count(*) from migrations')"
  if [ "$ledger" = 174 ]; then pass "ledger unchanged at $ledger"; else fail "ledger is '$ledger', expected 174"; fi
  if grep -qiE 'unknown migration|migration .*0159|replay' "$OUT/old-backend.log"; then
    fail "old backend log mentions an unknown or replayed migration"
  else
    pass "no organization migration replayed by the old backend"
  fi
  s="$(login "http://127.0.0.1:$OLD_PORT" "$SESS/jar-old.txt")"; expect_status "legacy login" 200 "$s"
  s="$(rpc "http://127.0.0.1:$OLD_PORT" get-profile "$SESS/jar-old.txt" "$OUT/old-profile.json" '{}')"; expect_status "legacy get-profile" 200 "$s"
  s="$(rpc "http://127.0.0.1:$OLD_PORT" get-teams "$SESS/jar-old.txt" "$OUT/old-teams.json" '{}')"; expect_status "legacy get-teams" 200 "$s"
  local teamid
  teamid="$(psql_iso "select team_id from team_profile_rel r join profile p on p.id=r.profile_id where p.email='$USER_EMAIL' limit 1")"
  if [ -n "$teamid" ]; then
    s="$(rpc "http://127.0.0.1:$OLD_PORT" get-projects "$SESS/jar-old.txt" "$OUT/old-projects.json" "$(jq -cn --arg t "$teamid" '{"team-id":$t}')")"
    expect_status "legacy get-projects (team permissions)" 200 "$s"
  else
    fail "no team found for $USER_EMAIL"
  fi
  local fid
  local read_email="$USER_EMAIL" read_jar="$SESS/jar-old.txt" s2
  if [ -n "${TEST_A_EMAIL:-}" ] && [ -n "${TEST_A_PASSWORD:-}" ]; then
    s2="$(login "http://127.0.0.1:$OLD_PORT" "$SESS/jar-old-a.txt" "$TEST_A_EMAIL" "$TEST_A_PASSWORD")"
    expect_status "legacy login as the file owner identity" 200 "$s2"
    if [ "$s2" = 200 ]; then read_email="$TEST_A_EMAIL"; read_jar="$SESS/jar-old-a.txt"; fi
  fi
  fid="$(psql_iso "select f.id from file f join project p on p.id = f.project_id join team_profile_rel r on r.team_id = p.team_id join profile pr on pr.id = r.profile_id where pr.email='$read_email' and f.deleted_at is null limit 1")"
  if [ -n "$fid" ]; then
    s="$(rpc "http://127.0.0.1:$OLD_PORT" get-file "$read_jar" "$OUT/old-file.json" "$(jq -cn --arg f "$fid" '{"id":$f}')")"
    expect_status "legacy get-file (read a native Design File)" 200 "$s"
    if [ "$s" = 200 ]; then
      local got; got="$(jq -r '.id // empty' "$OUT/old-file.json" 2>/dev/null)" || got=""
      if [ "$got" = "$fid" ]; then pass "file id unchanged after the old backend read it ($got)"; else fail "file id mismatch: read '$fid', got '$got'"; fi
    fi
  else
    echo "note: no design file is visible to $read_email; get-file read check skipped"
  fi
  echo "-- migration/startup lines --"
  grep -iE "migration|ledger|unknown|error" "$OUT/old-backend.log" | tail -10
}

stop_old_backend_process() {
  stop_owned old-backend "$OLD_PORT" group
}

mode_stop_old_backend() {
  MODE_NAME="stop-old-backend"; MODE_MIN_CHECKS=1
  stop_old_backend_process
  mode_complete
}

write_smoke_files() {
  local serve="$OUT/serve-old.mjs" config="$ISO_STATE/frontend/playwright/old-smoke.config.js"
  cat > "$serve" <<EOF
import http from "node:http";
import fs from "node:fs";
import path from "node:path";
const ROOT = path.join("$ISO_STATE", "frontend/resources/public");
const OBJECTS = path.join("$ISO_STATE", "objects");
const PORT = Number(process.env.ISOLATED_WEB_PORT || $SMOKE_PORT);
const BACKEND = { host: "127.0.0.1", port: $OLD_PORT };
const MIME = { ".html": "text/html; charset=utf-8", ".js": "text/javascript; charset=utf-8", ".mjs": "text/javascript; charset=utf-8", ".css": "text/css; charset=utf-8", ".json": "application/json; charset=utf-8", ".map": "application/json", ".wasm": "application/wasm", ".svg": "image/svg+xml", ".png": "image/png", ".jpg": "image/jpeg", ".jpeg": "image/jpeg", ".gif": "image/gif", ".ico": "image/x-icon", ".woff": "font/woff", ".woff2": "font/woff2", ".ttf": "font/ttf", ".otf": "font/otf", ".txt": "text/plain; charset=utf-8" };
function proxy(req, res) {
  const opts = { host: BACKEND.host, port: BACKEND.port, method: req.method, path: req.url, headers: { ...req.headers, host: "127.0.0.1:" + BACKEND.port } };
  const p = http.request(opts, (pr) => {
    const accel = pr.headers["x-accel-redirect"];
    if (typeof accel === "string" && accel.startsWith("/internal/assets/")) { pr.resume(); const rel = decodeURIComponent(accel.slice("/internal/assets/".length)); return serveFile(OBJECTS, rel, res, false); }
    res.writeHead(pr.statusCode || 502, pr.headers); pr.pipe(res);
  });
  p.on("error", (err) => { res.writeHead(502, { "content-type": "text/plain" }); res.end("old-backend proxy error: " + err.message + "\n"); });
  req.pipe(p);
}
function serveFile(base, rel, res, fallbackIndex) {
  const target = path.join(base, rel);
  if (!target.startsWith(base)) { res.writeHead(403); return res.end("forbidden"); }
  fs.stat(target, (err, st) => {
    if (!err && st.isFile()) { res.writeHead(200, { "content-type": MIME[path.extname(target)] || "application/octet-stream" }); return fs.createReadStream(target).pipe(res); }
    if (!err && st.isDirectory()) return serveFile(base, path.join(rel, "index.html"), res, false);
    if (fallbackIndex) return serveFile(base, "index.html", res, false);
    res.writeHead(404, { "content-type": "text/plain" }); res.end("not found");
  });
}
const server = http.createServer((req, res) => {
  const p = new URL(req.url, "http://127.0.0.1:" + PORT).pathname;
  if (p.startsWith("/api/")) return proxy(req, res);
  if (p.startsWith("/assets")) return proxy(req, res);
  if (p.startsWith("/ws/")) return proxy(req, res);
  if (p.startsWith("/internal/assets/")) return serveFile(OBJECTS, decodeURIComponent(p.slice("/internal/assets/".length)), res, false);
  return serveFile(ROOT, p.replace(/^\/+/, ""), res, true);
});
server.listen(PORT, "127.0.0.1", () => console.log("old-backend frontend on http://127.0.0.1:" + PORT));
EOF
  cat > "$config" <<EOF
import { defineConfig, devices } from "@playwright/test";
const ISO = "$ISO_STATE";
process.env.PLAYWRIGHT_BROWSERS_PATH ??= "$HOME/.local/state/logos-penpot-native/playwright-browsers";
export default defineConfig({
  testDir: ISO + "/frontend/playwright/ui/specs",
  testMatch: /logos-native-undo-redo-acceptance\\.spec\\.js\$/,
  outputDir: ISO + "/evidence/old-smoke-results",
  fullyParallel: false,
  workers: 1,
  timeout: 5 * 60 * 1000,
  expect: { timeout: 30000 },
  reporter: [["list"]],
  use: {
    ...devices["Desktop Chrome"],
    baseURL: "http://127.0.0.1:$SMOKE_PORT",
    storageState: ISO + "/evidence/iso-storage-state.json",
    headless: true,
    locale: "en-US",
    viewport: { width: 1600, height: 1000 },
    screenshot: "off",
    trace: "off",
    video: "off",
    launchOptions: { args: ["--no-sandbox"] },
  },
});
EOF
}

mode_old_smoke() {
  MODE_NAME="old-smoke"; MODE_MIN_CHECKS=3
  port_open "$OLD_PORT" || { fail "old backend is not running on $OLD_PORT"; return 0; }
  if port_open "$SMOKE_PORT"; then
    fail "port $SMOKE_PORT is already in use by another process; refusing to start and never killing it"
    return 0
  fi
  pass "port $SMOKE_PORT is free before startup"
  write_smoke_files
  # Own process group, identity recorded at launch, before the server binds.
  if ! ISOLATED_WEB_PORT="$SMOKE_PORT" launch_owned old-smoke "$OUT/old-smoke.pid" \
         "serve-old.mjs" node "$OUT/serve-old.mjs" > "$OUT/old-smoke-serve.log" 2>&1; then
    cat -- "$OUT/old-smoke-serve.log"
    return 0
  fi
  if own_listener old-smoke "$SMOKE_PORT" "serve-old.mjs"; then
    pass "recorded ownership of the smoke server"
  fi
  local rc
  (
    cd "$ISO_STATE/frontend" || exit 2
    LOGOS_NATIVE_ORIGIN="http://127.0.0.1:$SMOKE_PORT" \
    LOGOS_EVIDENCE_DIR="$OUT/old-smoke-evidence" \
    PLAYWRIGHT_BROWSERS_PATH="$HOME/.local/state/logos-penpot-native/playwright-browsers" \
    ./node_modules/.bin/playwright test --config "$ISO_STATE/frontend/playwright/old-smoke.config.js"
  ) > "$OUT/old-smoke.log" 2>&1
  rc=$?
  cat -- "$OUT/old-smoke.log"
  if [ "$rc" = 0 ]; then
    pass "established Workspace undo/redo smoke passed against the rollback build"
  else
    fail "Workspace smoke against the rollback build failed (exit $rc); see old-smoke.log"
  fi
  stop_smoke_server
  mode_complete
}

stop_smoke_server() {
  stop_owned old-smoke "$SMOKE_PORT" group
  python3 -c 'import os,sys; [os.remove(p) for p in sys.argv[1:] if os.path.exists(p)]' "$ISO_STATE/frontend/playwright/old-smoke.config.js" 2>/dev/null || true
}

mode_failure() {
  MODE_NAME="failure"; MODE_MIN_CHECKS=3
  if port_open "$FAIL_PORT"; then
    fail "port $FAIL_PORT is already in use by another process; refusing to start and never killing it"
    return 0
  fi
  local before after log="$OUT/failure.log" rc
  before="$(psql_iso 'select count(*) from migrations'):$(psql_iso 'select count(*) from logos_organization')"
  (
    cd "$REPO/backend" || exit 2
    export PENPOT_FLAGS='' PENPOT_NREPL_SERVER_PORT='' PENPOT_HTTP_SERVER_PORT=''
    source ./scripts/_env
    export PENPOT_HTTP_SERVER_HOST=127.0.0.1
    export PENPOT_HTTP_SERVER_PORT="$FAIL_PORT"
    export PENPOT_DATABASE_URI=postgresql://127.0.0.1:5999/penpot_restore
    export PENPOT_DATABASE_USERNAME=navidrezadoost PENPOT_DATABASE_PASSWORD=
    export PENPOT_REDIS_URI=redis://127.0.0.1:6381/4
    export PENPOT_SECRET_KEY=b2b-failure-rehearsal
    export PENPOT_FLAGS="$PENPOT_FLAGS enable-registration disable-admin-console"
    exec timeout 90 clojure -M:dev -m app.main
  ) > "$log" 2>&1
  rc=$?
  echo "== deliberate deployment failure (invalid database URI), exit=$rc =="
  if [ "$rc" != 0 ]; then pass "broken build exited non-zero ($rc)"; else fail "broken build exited 0"; fi
  if port_open "$FAIL_PORT"; then fail "broken build left a listener on $FAIL_PORT"; else pass "no listener on $FAIL_PORT"; fi
  after="$(psql_iso 'select count(*) from migrations'):$(psql_iso 'select count(*) from logos_organization')"
  if [ "$before" = "$after" ]; then pass "isolated database unchanged ($after)"; else fail "database changed: $before -> $after"; fi
  echo "-- failure output --"
  grep -iE "error|exception|refused" "$log" | head -5
  mode_complete
}

mode_selftest_probe() {
  MODE_NAME="selftest-probe"; MODE_MIN_CHECKS=1
  local i=1 n="${SELFTEST_FAILURES:-1}"
  echo "== selftest probe: $n deliberate failure(s) =="
  pass "selftest control pass"
  while [ "$i" -le "$n" ]; do
    fail "SELFTEST-INJECTED-FAILURE-$i (deliberate)"
    i=$((i+1))
  done
  echo "db_orgs=$(psql_iso 'select count(*) from logos_organization')"
  mode_complete
}

mode_selftest() {
  MODE_NAME="selftest"; MODE_MIN_CHECKS=11
  local n before after rc log
  echo "== negative self-test: the harness must fail when an assertion fails =="
  for n in 1 2; do
    log="$OUT/selftest-probe-$n.txt"
    before="$(psql_iso 'select count(*) from logos_organization')"
    OUT="$OUT/probe-$n" SELFTEST_FAILURES="$n" bash "$0" selftest-probe > "$log" 2>&1
    rc=$?
    after="$(psql_iso 'select count(*) from logos_organization')"
    mkdir -p "$OUT/probe-$n"
    if [ "$rc" != 0 ]; then pass "n=$n: harness returned nonzero ($rc)"; else fail "n=$n: harness returned 0 despite a failed assertion"; fi
    expect_contains "n=$n: failure is logged" "$log" "SELFTEST-INJECTED-FAILURE-1"
    if [ "$n" -ge 2 ]; then expect_contains "n=$n: second failure is logged" "$log" "SELFTEST-INJECTED-FAILURE-2"; fi
    if grep -q "RESULT: PASS" "$log"; then fail "n=$n: an overall PASS was printed"; else pass "n=$n: no overall PASS printed"; fi
    expect_contains "n=$n: probe reports a failing result" "$log" "RESULT: FAIL"
    if [ "$before" = "$after" ]; then pass "n=$n: database unchanged ($after)"; else fail "n=$n: database changed $before -> $after"; fi
  done
  mode_complete
}

# --- error-propagation negative tests (section A) ---------------------------
# Each probe takes one failure path the old harness could swallow. The probe
# must exit nonzero and print RESULT: FAIL; the parent asserts both, so no
# overall PASS is possible when a required command fails without an explicit
# classification.

probe_child_rc() { echo "probe child returning 3 with no classification"; return 3; }

probe_required_command() { require_success "probe required command (must fail)" false; }

probe_empty_response() {
  local body="$OUT/empty-response.json"
  : > "$body"
  expect_json "probe empty response" "$body"
}

probe_invalid_response() {
  local body="$OUT/invalid-response.json"
  printf 'this is not json\n' > "$body"
  expect_json "probe invalid response" "$body"
}

probe_startup_failure() {
  if wait_http "$FAIL_PORT" 2; then
    fail "probe startup: unexpected listener on $FAIL_PORT"
  else
    fail "probe startup: nothing answered on $FAIL_PORT (expected startup failure)"
  fi
}

probe_teardown_failure() {
  local pid
  sleep 300 & pid=$!
  own_record probe-teardown "$pid" "probe-identity-that-does-not-match"
  stop_owned probe-teardown ""
  if proc_alive "$pid"; then
    pass "probe teardown: process survived the refused stop (pid $pid)"
    kill -KILL "$pid" 2>/dev/null || true
  else
    fail "probe teardown: process was stopped despite the identity mismatch"
  fi
  own_clear probe-teardown
  wait "$pid" 2>/dev/null || true
}

# --- process-ownership race and negative tests ------------------------------

write_test_listener_server() { # writes $OUT/test-listener.mjs
  cat > "$OUT/test-listener.mjs" <<'EOF'
import http from "node:http";
const port = Number(process.env.TEST_LISTEN_PORT || 0);
const server = http.createServer((req, res) => { res.writeHead(200); res.end("ok\n"); });
server.listen(port, "127.0.0.1", () => console.log("test listener on " + port));
EOF
}

# Start an unrelated listener in its own process group. It stands in for a
# foreign service that takes a port; the harness must never claim or stop it.
TEST_LISTENER_PID=""
start_test_listener() { # NAME PORT
  local name="$1" port="$2"
  local pidfile="$OUT/$name.pid" i=0 pid
  write_test_listener_server
  python3 -c 'import os,sys; os.path.exists(sys.argv[1]) and os.remove(sys.argv[1])' "$pidfile"
  setsid bash -c 'printf "%s\n" "$$" > "$1"; shift; exec "$@"' _ "$pidfile" \
    env TEST_LISTEN_PORT="$port" node "$OUT/test-listener.mjs" > "$OUT/$name.log" 2>&1 &
  while [ "$i" -lt 100 ]; do
    if [ -s "$pidfile" ]; then
      pid="$(head -1 "$pidfile")"
      if [ -n "$pid" ] && port_open "$port"; then TEST_LISTENER_PID="$pid"; return 0; fi
    fi
    sleep 0.1; i=$((i+1))
  done
  return 1
}

# 1. Another process takes the port after the preflight free-port check.
probe_port_race() {
  local foreign
  require_idle_port "port race preflight" "$OWN_TEST_PORT"
  if ! start_test_listener "race-foreign" "$OWN_TEST_PORT"; then
    fail "port race: could not start the unrelated listener"
    return 0
  fi
  foreign="$TEST_LISTENER_PID"
  # The harness launches its own child for the same port. The bind fails, and
  # the child stays alive so the ownership record is about a live process.
  # The trailing `; :` stops bash from exec'ing the sleep, which would drop the
  # identity token from the command line.
  launch_owned race-child "$OUT/race-child.pid" "test-listener.mjs" \
    bash -c "env TEST_LISTEN_PORT=$OWN_TEST_PORT node '$OUT/test-listener.mjs' || sleep 60; :" \
    > "$OUT/race-child.log" 2>&1 || true
  if own_listener race-child "$OWN_TEST_PORT" "test-listener.mjs"; then
    fail "port race: claimed ownership of a listener it did not start"
  else
    pass "port race: refused to claim the listener it did not start"
  fi
  stop_owned race-child "" group
  own_clear race-child
  if proc_alive "$foreign"; then
    pass "port race: the unrelated listener survived"
  else
    fail "port race: the unrelated listener was killed"
  fi
  kill -KILL "$foreign" 2>/dev/null || true
  wait "$foreign" 2>/dev/null || true
}

# 2. The launched child exits before it binds the port.
probe_child_exits() {
  local pid i=0
  if ! launch_owned child-exits "$OUT/child-exits.pid" "sleep" sleep 2; then
    fail "child exits: the probe child never started"
    return 0
  fi
  pid="$(head -1 "$OUT/child-exits.pid")"
  while [ "$i" -lt 60 ] && proc_alive "$pid"; do sleep 0.1; i=$((i+1)); done
  if own_listener child-exits "$OWN_TEST_PORT2" "sleep"; then
    fail "child exits: claimed ownership although nothing bound the port"
  else
    pass "child exits: reported the missing listener"
  fi
  own_clear child-exits
}

# 3. The recorded pid now belongs to a different process.
probe_stale_record() {
  local pid rec="$OWNED_DIR/probe-stale.rec"
  sleep 300 & pid=$!
  # A start time of 1 can never match the live process: the pid was "reused".
  printf '%s %s %s %s\n' "$pid" 1 "$(proc_pgid "$pid")" sleep > "$rec"
  stop_owned probe-stale ""
  if proc_alive "$pid"; then pass "probe stale record: reused pid survived"; else fail "probe stale record: pid was killed"; fi
  own_clear probe-stale
  kill -KILL "$pid" 2>/dev/null || true
  wait "$pid" 2>/dev/null || true
}

# 4. The listener is an unrelated process with the same command line.
probe_similar_cmdline() {
  local foreign own_child
  if ! start_test_listener "similar-foreign" "$OWN_TEST_PORT3"; then
    fail "similar cmdline: could not start the unrelated listener"
    return 0
  fi
  foreign="$TEST_LISTENER_PID"
  # Our own child runs the same program, in its own group, on another port.
  if ! launch_owned similar-child "$OUT/similar-child.pid" "test-listener.mjs" \
         env TEST_LISTEN_PORT=0 node "$OUT/test-listener.mjs" > "$OUT/similar-child.log" 2>&1; then
    cat -- "$OUT/similar-child.log"
    fail "similar cmdline: the probe child never started"
    kill -KILL "$foreign" 2>/dev/null || true
    return 0
  fi
  own_child="$(head -1 "$OUT/similar-child.pid")"
  if own_listener similar-child "$OWN_TEST_PORT3" "test-listener.mjs"; then
    fail "similar cmdline: claimed a foreign listener because its command line matched"
  else
    pass "similar cmdline: refused the foreign listener despite the matching command line"
  fi
  stop_owned similar-child "" group
  if proc_alive "$own_child"; then
    fail "similar cmdline: the harness could not stop its own child (pid $own_child)"
  else
    pass "similar cmdline: the harness stopped only its own child"
  fi
  if proc_alive "$foreign"; then
    pass "similar cmdline: the unrelated listener survived"
  else
    fail "similar cmdline: the unrelated listener was killed"
  fi
  kill -KILL "$foreign" 2>/dev/null || true
  wait "$foreign" 2>/dev/null || true
}

# 5. A stale record points at a process group the harness did not create.
probe_stale_group() {
  local pid pgid own_pgid other
  sleep 300 & pid=$!
  pgid="$(proc_pgid "$pid")"
  own_pgid="$(proc_pgid $$)"
  other=$((pgid + 1))
  # 5a. the record names a group the process is not in
  printf '%s %s %s %s\n' "$pid" "$(proc_starttime "$pid")" "$other" sleep > "$OWNED_DIR/probe-stale-group.rec"
  stop_owned probe-stale-group "" group
  if proc_alive "$pid"; then
    pass "stale group: process survived the refused group stop"
  else
    fail "stale group: the process was signalled"
  fi
  # 5b. the record names the harness's own group
  printf '%s %s %s %s\n' "$pid" "$(proc_starttime "$pid")" "$own_pgid" sleep > "$OWNED_DIR/probe-stale-group.rec"
  stop_owned probe-stale-group "" group
  if proc_alive "$pid"; then
    pass "stale group: harness group was never signalled"
  else
    fail "stale group: a signal reached the harness group"
  fi
  own_clear probe-stale-group
  kill -KILL "$pid" 2>/dev/null || true
  wait "$pid" 2>/dev/null || true
}

probe_foreign_port_holder() {
  local dead rec="$OWNED_DIR/probe-foreign.rec" pid
  if ! start_test_listener "probe-foreign" "$OWN_TEST_PORT"; then
    fail "probe foreign port: could not start the unrelated listener"
    return 0
  fi
  pid="$TEST_LISTENER_PID"
  sleep 0.2 & dead=$!
  wait "$dead" 2>/dev/null || true
  printf '%s %s %s %s\n' "$dead" 0 0 sleep > "$rec"
  stop_owned probe-foreign "$OWN_TEST_PORT"
  if proc_alive "$pid"; then
    pass "probe foreign port: unrelated listener survived the refused stop"
    kill -KILL "$pid" 2>/dev/null || true
  else
    fail "probe foreign port: unrelated listener was killed"
  fi
  wait "$pid" 2>/dev/null || true
}

probe_unrelated_listener() {
  local pid
  if ! start_test_listener "probe-unrelated" "$OWN_TEST_PORT"; then
    fail "probe unrelated listener: could not start the unrelated listener"
    return 0
  fi
  pid="$TEST_LISTENER_PID"
  require_idle_port "probe unrelated listener" "$OWN_TEST_PORT"
  if proc_alive "$pid"; then
    pass "probe unrelated listener: foreign listener survived the refusal"
    kill -KILL "$pid" 2>/dev/null || true
  else
    fail "probe unrelated listener: foreign listener was killed"
  fi
  wait "$pid" 2>/dev/null || true
}

mode_probe() {
  MODE_NAME="probe"; MODE_MIN_CHECKS=1
  local case_name="${PROBE_CASE:-}"
  echo "== probe case: $case_name =="
  case "$case_name" in
    child-rc)           run_logged_checked "$OUT/probe-child-rc.txt" probe_child_rc ;;
    required-command)   probe_required_command ;;
    empty-response)     probe_empty_response ;;
    invalid-response)   probe_invalid_response ;;
    startup-failure)    probe_startup_failure ;;
    teardown-failure)   probe_teardown_failure ;;
    stale-record)       probe_stale_record ;;
    foreign-port)       probe_foreign_port_holder ;;
    unrelated-listener) probe_unrelated_listener ;;
    port-race)          probe_port_race ;;
    child-exits)        probe_child_exits ;;
    similar-cmdline)    probe_similar_cmdline ;;
    stale-group)        probe_stale_group ;;
    *) fail "unknown probe case '$case_name'"; return 0 ;;
  esac
  mode_complete
}

# A probe must exit nonzero and print a failing result, its classification
# marker must appear, the isolated database must not change, no ownership
# record may be left behind, and a port used by the case must be free again.
negative_probe_case() { # CASE MARKER [PORT]
  local case_name="$1" marker="$2" port="${3:-}" dir="$OUT/probe-$1" log="$OUT/negative-$1.log" rc
  local before after leftovers
  mkdir -p "$dir"; chmod 700 "$dir"
  before="$(psql_iso 'select count(*) from logos_organization')"
  PROBE_CASE="$case_name" OUT="$dir" bash "$0" probe > "$log" 2>&1
  rc=$?
  cat -- "$log"
  after="$(psql_iso 'select count(*) from logos_organization')"
  if [ "$rc" != 0 ]; then
    pass "$case_name: probe exited nonzero ($rc)"
  else
    fail "$case_name: probe exited 0 (the failure was swallowed)"
  fi
  if grep -q "RESULT: PASS" "$log"; then
    fail "$case_name: an overall PASS was printed"
  elif grep -q "RESULT: FAIL" "$log"; then
    pass "$case_name: reported RESULT: FAIL"
  else
    fail "$case_name: no result line was printed"
  fi
  expect_contains "$case_name: classified" "$log" "$marker"
  if [ "$before" = "$after" ]; then
    pass "$case_name: isolated database unchanged (orgs=$after)"
  else
    fail "$case_name: database changed $before -> $after"
  fi
  leftovers="$(find "$dir/owned" -name '*.rec' 2>/dev/null | wc -l | tr -d ' ')"
  if [ "$leftovers" = 0 ]; then
    pass "$case_name: no ownership record left behind"
  else
    fail "$case_name: $leftovers ownership record(s) left behind"
  fi
  if [ -n "$port" ]; then
    if port_open "$port"; then
      fail "$case_name: port $port still has a listener"
    else
      pass "$case_name: port $port released"
    fi
  fi
}

mode_error_selftest() {
  MODE_NAME="error-selftest"; MODE_MIN_CHECKS=30
  echo "== negative tests: an unclassified command failure must not pass =="
  negative_probe_case "child-rc"           "no explicit classification"
  negative_probe_case "required-command"   "required command failed"
  negative_probe_case "empty-response"     "response body is empty"
  negative_probe_case "invalid-response"   "not valid JSON"
  negative_probe_case "startup-failure"    "nothing answered"
  negative_probe_case "teardown-failure"   "refusing to stop"
  mode_complete
}

mode_ownership_selftest() {
  MODE_NAME="ownership-selftest"; MODE_MIN_CHECKS=46
  echo "== negative tests: never claim or stop a process this run did not start =="
  negative_probe_case "port-race"          "refusing to claim ownership" "$OWN_TEST_PORT"
  negative_probe_case "child-exits"        "exited before binding" "$OWN_TEST_PORT2"
  negative_probe_case "stale-record"       "was reused"
  negative_probe_case "similar-cmdline"    "refusing to claim ownership" "$OWN_TEST_PORT3"
  negative_probe_case "stale-group"        "refusing group stop"
  negative_probe_case "foreign-port"       "still held by another process" "$OWN_TEST_PORT"
  negative_probe_case "unrelated-listener" "already in use" "$OWN_TEST_PORT"
  echo "== positive control: a listener this run started is stopped =="
  local pid
  write_test_listener_server
  if launch_owned ownsel-positive "$OUT/ownsel-positive.pid" "test-listener.mjs" \
       env TEST_LISTEN_PORT="$OWN_TEST_PORT2" node "$OUT/test-listener.mjs" \
       > "$OUT/ownsel-positive.log" 2>&1; then
    pid="$(head -1 "$OUT/ownsel-positive.pid")"
    pass "ownership: launched the service in its own group (pid $pid)"
    if own_listener ownsel-positive "$OWN_TEST_PORT2" "test-listener.mjs"; then
      pass "ownership: proved the listener belongs to the launched process"
    fi
    stop_owned ownsel-positive "$OWN_TEST_PORT2" group
    if proc_alive "$pid"; then fail "ownership: the service survived its stop"; else pass "ownership: the service stopped"; fi
    if port_open "$OWN_TEST_PORT2"; then fail "ownership: port $OWN_TEST_PORT2 still bound"; else pass "ownership: port $OWN_TEST_PORT2 released"; fi
    if [ -f "$OWNED_DIR/ownsel-positive.rec" ]; then fail "ownership: record left behind"; else pass "ownership: record cleared"; fi
  else
    cat -- "$OUT/ownsel-positive.log" 2>/dev/null || true
    fail "ownership: positive control service did not start on $OWN_TEST_PORT2"
  fi
  mode_complete
}

live_listener_snapshot() { # snapshot every configured live TCP listener
  local p
  for p in $LIVE_PORTS; do
    printf '%s ' "$p"
    ss -ltnpH "sport = :$p" 2>/dev/null || true
  done
}

mode_ownership_guard_selftest() {
  MODE_NAME="ownership-guard-selftest"; MODE_MIN_CHECKS=15
  local live_port log before after rc var
  live_port="${LIVE_PORTS%% *}"
  for var in OWN_TEST_PORT OWN_TEST_PORT2 OWN_TEST_PORT3; do
    log="$OUT/ownership-live-port-guard-$var.log"
    before="$(live_listener_snapshot)"
    env "$var=$live_port" bash "$0" ownership-selftest > "$log" 2>&1
    rc=$?
    after="$(live_listener_snapshot)"
    if [ "$rc" -ne 0 ]; then pass "$var live-port override: child exited nonzero ($rc)"; else fail "$var live-port override: child exited zero"; fi
    if grep -q "configured port '$live_port' is a live service port" "$log"; then
      pass "$var live-port override: guard rejected port $live_port before test entry"
    else
      fail "$var live-port override: guard did not reject port $live_port"
    fi
    if ! grep -qE '== negative tests:|== positive control:' "$log"; then
      pass "$var live-port override: no ownership-test process launch phase was entered"
    else
      fail "$var live-port override: ownership-test process launch phase was entered"
    fi
    if ! grep -q 'RESULT: PASS' "$log"; then pass "$var live-port override: no overall PASS was printed"; else fail "$var live-port override: overall PASS was printed"; fi
    if [ "$before" = "$after" ]; then pass "$var live-port override: live listener state unchanged"; else fail "$var live-port override: live listener state changed"; fi
  done
  mode_complete
}

# --- dispatch ---------------------------------------------------------------
finish() {
  local npass nfail
  # A mode that never reached its end marker stopped early on an unclassified
  # failure (a nonzero child, a failed command, a closed pipe). That is a
  # failure even when nothing else recorded one.
  if [ "$MODE_OK" != 1 ]; then
    fail "mode '${MODE_NAME:-?}' stopped before its end marker (unclassified failure)"
  fi
  # A mode records a known number of checks; a short run did not test what it
  # claims to test.
  npass="$(wc -l < "$PASSFILE" | tr -d ' ')"
  if [ "$npass" -lt "$MODE_MIN_CHECKS" ]; then
    fail "mode '${MODE_NAME:-?}' recorded only $npass checks, expected at least $MODE_MIN_CHECKS"
  fi
  npass="$(wc -l < "$PASSFILE" | tr -d ' ')"
  nfail="$(wc -l < "$FAILFILE" | tr -d ' ')"
  if [ "$nfail" = 0 ]; then
    echo "RESULT: PASS ($npass checks, 0 failures)"
    exit 0
  fi
  echo "RESULT: FAIL ($npass passed, $nfail failed)"
  exit 1
}

cmd="${1:-}"
case "$cmd" in
  inventory)        guard_isolation >/dev/null; mode_inventory "${2:-snapshot}" ;;
  guard)            mode_guard ;;
  guard-selftest)   mode_guard_selftest ;;
  legacy-off)       guard_isolation; load_identity; mode_legacy_off ;;
  org-on)           guard_isolation; load_identity; mode_org_on ;;
  org-off)          guard_isolation; load_identity; mode_org_off ;;
  old-backend)      guard_isolation; load_identity; mode_old_backend ;;
  old-smoke)        guard_isolation; mode_old_smoke ;;
  stop-old-backend) mode_stop_old_backend ;;
  failure)          guard_isolation; mode_failure ;;
  selftest)         guard_isolation; mode_selftest ;;
  selftest-probe)   mode_selftest_probe ;;
  error-selftest)   mode_error_selftest ;;
  probe)            guard_isolation; mode_probe ;;
  ownership-selftest) guard_isolation; mode_ownership_selftest ;;
  ownership-guard-selftest) guard_isolation; mode_ownership_guard_selftest ;;
  *)
    echo "usage: $0 {inventory|guard|guard-selftest|legacy-off|org-on|org-off|old-backend|old-smoke|stop-old-backend|failure|selftest|error-selftest|ownership-selftest|ownership-guard-selftest}" >&2
    echo "       (internal: selftest-probe, probe with PROBE_CASE set)" >&2
    exit 2
    ;;
esac

finish
