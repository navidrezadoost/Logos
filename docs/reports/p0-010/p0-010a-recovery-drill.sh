#!/usr/bin/env bash
# P0-010A reproducible recovery drill for the native Logos stack.
#
# Creates an owner-only logical backup of the live Penpot database plus its
# filesystem object storage, then restores both into an isolated PostgreSQL
# instance and an isolated object-storage directory.
#
# Safety rules enforced here:
#   * the live cluster is only read (pg_dump / SELECT);
#   * PostgreSQL is never restarted, and the live data directory is never copied;
#   * the isolated instance uses its own data directory and a port that is
#     checked to be free before use;
#   * the live backend is never pointed at the restored instance;
#   * nothing is deleted, and no archive or credential is written inside Git.
#
# The live object-storage root is resolved from the verified runtime config
# (the running backend's PENPOT_OBJECTS_STORAGE_FS_DIRECTORY, then the Nginx
# /internal/assets alias) instead of a guessed path. A failure stops only the
# isolated instance this script started, never one it did not create.
#
# Usage:  bash docs/reports/p0-010/p0-010a-recovery-drill.sh
#         bash docs/reports/p0-010/p0-010a-recovery-drill.sh --print-config
# Exit codes: 0 ok, 2 blocked (safety precondition failed).

set -euo pipefail

LIVE_PORT="${LIVE_PORT:-5433}"
LIVE_DB="${LIVE_DB:-penpot}"
LIVE_USER="${LIVE_USER:-penpot}"
LIVE_HTTP_PORT="${LIVE_HTTP_PORT:-6060}"
ISOLATED_PORT="${ISOLATED_PORT:-5544}"
ADMIN_USER="${ADMIN_USER:-$(id -un)}"
NATIVE_STATE="${NATIVE_STATE:-$HOME/.local/state/logos-penpot-native}"
NGINX_CONF="${NGINX_CONF:-$NATIVE_STATE/nginx/nginx.conf}"
INDEPENDENT_BACKUP_DIR="${INDEPENDENT_BACKUP_DIR:-}"
STAMP="$(date +%Y%m%dT%H%M%S)"
BACKUP_DIR="$NATIVE_STATE/backups/p0-010a-$STAMP"
RESTORE_DIR="$NATIVE_STATE/p0-010a-restore/$STAMP"
PRINT_CONFIG=0
[ "${1:-}" = "--print-config" ] && PRINT_CONFIG=1

blocked() { echo "BLOCKED: $*" >&2; exit 2; }

for tool in psql pg_dump pg_dumpall pg_restore initdb pg_ctl pg_isready cp find sha256sum; do
  command -v "$tool" >/dev/null || blocked "required tool not found: $tool"
done

# Resolve the live object-storage root from the verified runtime configuration
# rather than assuming a path. Precedence:
#   1. ASSETS_DIR, when the operator sets it explicitly;
#   2. the running backend's PENPOT_OBJECTS_STORAGE_FS_DIRECTORY;
#   3. the Nginx /internal/assets alias that serves the same objects.
# Fails closed when nothing resolves, so an incorrect directory is never copied.
resolve_assets_dir() {
  if [ -n "${ASSETS_DIR:-}" ]; then printf '%s' "$ASSETS_DIR"; return 0; fi

  local pid found
  if command -v ss >/dev/null 2>&1; then
    pid="$(ss -ltnp 2>/dev/null \
      | grep -E "[:.]${LIVE_HTTP_PORT}[[:space:]]" \
      | grep -o 'pid=[0-9]*' | head -n1 | cut -d= -f2 || true)"
    if [ -n "$pid" ] && [ -r "/proc/$pid/environ" ]; then
      found="$(tr '\0' '\n' < "/proc/$pid/environ" \
        | sed -n 's/^PENPOT_OBJECTS_STORAGE_FS_DIRECTORY=//p' | head -n1 || true)"
      if [ -n "$found" ]; then printf '%s' "${found%/}"; return 0; fi
    fi
  fi

  if [ -r "$NGINX_CONF" ]; then
    found="$(grep -A3 '/internal/assets' "$NGINX_CONF" 2>/dev/null \
      | awk '$1 == "alias" { gsub(/;/, "", $2); print $2; exit }' || true)"
    if [ -n "$found" ]; then printf '%s' "${found%/}"; return 0; fi
  fi

  return 1
}

ASSETS_DIR="$(resolve_assets_dir || true)"
[ -n "$ASSETS_DIR" ] \
  || blocked "cannot resolve the live object-storage directory; set ASSETS_DIR explicitly"
[ -d "$ASSETS_DIR" ] || blocked "object storage directory not found: $ASSETS_DIR"

if [ "$PRINT_CONFIG" = 1 ]; then
  cat <<EOF
LIVE_PORT=$LIVE_PORT
LIVE_DB=$LIVE_DB
LIVE_USER=$LIVE_USER
LIVE_HTTP_PORT=$LIVE_HTTP_PORT
ISOLATED_PORT=$ISOLATED_PORT
NATIVE_STATE=$NATIVE_STATE
NGINX_CONF=$NGINX_CONF
ASSETS_DIR=$ASSETS_DIR
INDEPENDENT_BACKUP_DIR=${INDEPENDENT_BACKUP_DIR:-<unset>}
BACKUP_DIR=$BACKUP_DIR
RESTORE_DIR=$RESTORE_DIR
EOF
  exit 0
fi

# Stop only the isolated instance this run starts. The data directory is the
# one created below, so a pre-existing cluster can never be stopped by mistake.
isolated_started=0
cleanup() {
  local rc=$?
  trap - EXIT INT TERM
  if [ "$isolated_started" = 1 ] && [ -f "$RESTORE_DIR/pgdata/postmaster.pid" ]; then
    echo "cleanup: stopping the isolated instance started by this drill" >&2
    pg_ctl -D "$RESTORE_DIR/pgdata" -m fast -w -t 30 stop >/dev/null 2>&1 || true
  fi
  exit "$rc"
}
trap cleanup EXIT TERM
trap 'exit 130' INT

[ -z "$(pg_isready -h 127.0.0.1 -p "$ISOLATED_PORT" -q && echo busy || true)" ] \
  || blocked "port $ISOLATED_PORT is already serving PostgreSQL"

echo "== 1. recovery point -> $BACKUP_DIR"
mkdir -p "$BACKUP_DIR" && chmod 700 "$BACKUP_DIR"
psql "host=127.0.0.1 port=$LIVE_PORT dbname=$LIVE_DB user=$LIVE_USER" \
     -A -F'|' -c "select now(), pg_current_wal_lsn(), txid_current_snapshot()::text,
                          pg_database_size('$LIVE_DB');" > "$BACKUP_DIR/recovery-point.txt"

pg_dump --format=custom --compress=6 --file="$BACKUP_DIR/penpot-baseline.dump" \
        "postgresql://127.0.0.1:$LIVE_PORT/$LIVE_DB"
pg_dumpall --roles-only --no-role-passwords --host=127.0.0.1 --port="$LIVE_PORT" \
           --username="$ADMIN_USER" > "$BACKUP_DIR/roles-no-passwords.sql"
chmod 600 "$BACKUP_DIR/penpot-baseline.dump" "$BACKUP_DIR/roles-no-passwords.sql"

find "$ASSETS_DIR" -type f -exec sha256sum {} + | sed "s# $ASSETS_DIR/#|#" \
  | LC_ALL=C sort > "$BACKUP_DIR/objects-live-before.sha256"
mkdir -p "$BACKUP_DIR/objects"
cp -a "$ASSETS_DIR/." "$BACKUP_DIR/objects/"
( cd "$BACKUP_DIR/objects" && find . -type f -exec sha256sum {} + | sed 's# \./#|#' \
  | LC_ALL=C sort ) > "$BACKUP_DIR/objects-copy.sha256"
cmp -s "$BACKUP_DIR/objects-live-before.sha256" "$BACKUP_DIR/objects-copy.sha256" \
  || blocked "object-storage copy differs from the live directory"

( cd "$BACKUP_DIR" && find . -type f ! -name 'MANIFEST.sha256' ! -name 'objects-live-*' \
    ! -name 'objects-copy.sha256' -printf '%P\n' | LC_ALL=C sort \
  | while read -r f; do printf '%s  %s\n' "$(sha256sum "$f" | cut -d' ' -f1)" "$f"; done ) \
  > "$BACKUP_DIR/MANIFEST.sha256"
chmod 600 "$BACKUP_DIR/MANIFEST.sha256"

echo "== 1b. independent backup copy"
if [ -n "$INDEPENDENT_BACKUP_DIR" ]; then
  mkdir -p "$INDEPENDENT_BACKUP_DIR"
  printf '%s\n' \
    "independent copy: $INDEPENDENT_BACKUP_DIR/$(basename "$BACKUP_DIR")" \
    > "$BACKUP_DIR/independent-copy.txt"
  cp -a "$BACKUP_DIR" "$INDEPENDENT_BACKUP_DIR/"
  chmod 600 "$BACKUP_DIR/independent-copy.txt"
  echo "   independent copy -> $INDEPENDENT_BACKUP_DIR/$(basename "$BACKUP_DIR")"
else
  cat > "$BACKUP_DIR/independent-copy.txt" <<'EOT'
independent copy: NONE
No independent device or location is configured (INDEPENDENT_BACKUP_DIR is
unset). The recovery point, the live database and the live object storage all
live on the same host and filesystem, so this backup is not independent of the
live data. Live migration rollout is BLOCKED until a verified copy exists on a
separate device or location.
EOT
  chmod 600 "$BACKUP_DIR/independent-copy.txt"
  echo "   WARNING: no independent backup copy; live migration rollout BLOCKED"
fi

echo "== 2. isolated instance -> $RESTORE_DIR"
mkdir -p "$RESTORE_DIR/sockets" && chmod 700 "$RESTORE_DIR" "$RESTORE_DIR/sockets"
initdb -D "$RESTORE_DIR/pgdata" -U "$ADMIN_USER" -E UTF8 --locale=C.UTF-8 \
       --auth-local=trust --auth-host=trust > "$RESTORE_DIR/initdb.log"
cat >> "$RESTORE_DIR/pgdata/postgresql.conf" <<EOF

# P0-010A isolated restore drill
listen_addresses = '127.0.0.1'
port = $ISOLATED_PORT
unix_socket_directories = '$RESTORE_DIR/sockets'
EOF
pg_ctl -D "$RESTORE_DIR/pgdata" -l "$RESTORE_DIR/startup.log" -w -t 30 start
isolated_started=1

ADMIN="host=127.0.0.1 port=$ISOLATED_PORT dbname=postgres user=$ADMIN_USER"
psql "$ADMIN" -v ON_ERROR_STOP=1 -c \
  "CREATE ROLE penpot SUPERUSER INHERIT CREATEROLE CREATEDB LOGIN NOREPLICATION NOBYPASSRLS;"
psql "$ADMIN" -v ON_ERROR_STOP=1 -c \
  "CREATE DATABASE penpot_restore OWNER penpot ENCODING 'UTF8' LC_COLLATE 'C.UTF-8' LC_CTYPE 'C.UTF-8' TEMPLATE template0;"
pg_restore --exit-on-error --no-owner --role=penpot \
  -d "postgresql://127.0.0.1:$ISOLATED_PORT/penpot_restore?user=$ADMIN_USER" \
  "$BACKUP_DIR/penpot-baseline.dump" > "$RESTORE_DIR/pg_restore.log" 2>&1

echo "== 3. isolated object storage -> $RESTORE_DIR/objects-restore"
mkdir -p "$RESTORE_DIR/objects-restore"
cp -a "$BACKUP_DIR/objects/." "$RESTORE_DIR/objects-restore/"

echo "== 4. compare live against restored"
REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
INVENTORY="$REPO_ROOT/docs/reports/p0-010/p0-010a-inventory.sql"
psql "host=127.0.0.1 port=$LIVE_PORT dbname=$LIVE_DB user=$LIVE_USER" -q \
     -f "$INVENTORY" > "$RESTORE_DIR/inventory-live.txt"
psql "host=127.0.0.1 port=$ISOLATED_PORT dbname=penpot_restore user=$ADMIN_USER" -q \
     -f "$INVENTORY" > "$RESTORE_DIR/inventory-restored.txt"
diff "$RESTORE_DIR/inventory-live.txt" "$RESTORE_DIR/inventory-restored.txt" \
  > "$RESTORE_DIR/inventory.diff" || true
echo "   diff lines (database name and physical size only is expected): $(wc -l < "$RESTORE_DIR/inventory.diff")"

echo "== 5. stop the isolated instance (data directory is kept for review)"
pg_ctl -D "$RESTORE_DIR/pgdata" -w -t 30 stop
isolated_started=0

echo
echo "recovery point: $BACKUP_DIR"
echo "restored copy : $RESTORE_DIR"
echo "restart with  : pg_ctl -D $RESTORE_DIR/pgdata -l $RESTORE_DIR/startup.log -w start"
