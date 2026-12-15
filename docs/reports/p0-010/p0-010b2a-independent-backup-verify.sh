#!/usr/bin/env bash
# P0-010B2A / P0-010B2B independent recovery package builder + verification.
#
# Builds a complete recovery package from the live runtime (read-only), copies
# it to an independent physical device (or, with --encrypt, writes only an
# authenticated encrypted archive there), verifies the copy with fresh SHA-256
# hashes read back from that destination, and rehearses a restore into isolated
# PostgreSQL and object-storage directories.
#
# Fail-closed rules:
#   * the destination must be a mount root on a physical block device whose
#     *disk* (block-device ancestry) differs from the live database and object
#     storage, so a different partition of the same disk is rejected too;
#   * symlinks, bind mounts, overlays and nested mount paths cannot bypass the
#     identity checks; the destination must be its own mount root (fsroot "/");
#   * the destination filesystem UUID is required and must match the expected
#     identity (a real backup cannot run without it);
#   * a fresh capacity check must pass before any copy;
#   * an existing package directory is never overwritten or deleted;
#   * the original recovery points under $NATIVE_STATE/backups are never touched;
#   * the isolated verification cluster is owned by this run: the cleanup trap
#     is installed *before* the first start, only this run's cluster is stopped,
#     and the listener is re-checked closed after cleanup;
#   * a same-device destination is rejected (use --simulate to test the
#     workflow on purpose, which is labelled SIMULATED and never reported PASS);
#   * with --encrypt the plaintext package never reaches the removable device,
#     the passphrase is read from a file (never argv), and the key file must
#     live on a different device from the destination and outside the git repo.
#   * the decrypted plaintext staging is kept (mode 700) for operator use and
#     is never deleted by this script; removal needs separate authorization.
#
# Usage:
#   DEST=/run/media/<user>/<label> DEST_EXPECT_UUID=<uuid> \
#     bash docs/reports/p0-010/p0-010b2a-independent-backup-verify.sh
#   DEST=... DEST_EXPECT_UUID=... PACKAGE_PASSPHRASE_FILE=~/.keys/backup.pass \
#     bash docs/reports/p0-010/p0-010b2a-independent-backup-verify.sh --encrypt
#   bash docs/reports/p0-010/p0-010b2a-independent-backup-verify.sh --simulate
#   bash docs/reports/p0-010/p0-010b2a-independent-backup-verify.sh \
#     --verify-package <package-dir>
# Exit codes: 0 verified, 2 blocked (safety), 1 verification failed, 20 simulated.
#
# Test hooks (never set in production):
#   REQUIRED_BYTES_OVERRIDE=<n>   force the capacity gate to fail
#   TEST_FORCE_SAME_DISK=1        pretend both devices share one physical disk
#   TEST_INTERRUPT_STEP=<n>       raise TERM at the named numbered step

set -euo pipefail

LIVE_PORT="${LIVE_PORT:-5433}"
LIVE_DB="${LIVE_DB:-penpot}"
LIVE_USER="${LIVE_USER:-penpot}"
LIVE_HTTP_PORT="${LIVE_HTTP_PORT:-6060}"
NATIVE_STATE="${NATIVE_STATE:-$HOME/.local/state/logos-penpot-native}"
NGINX_CONF="${NGINX_CONF:-$NATIVE_STATE/nginx/nginx.conf}"
VERIFY_PORT="${VERIFY_PORT:-5550}"
ADMIN_USER="${ADMIN_USER:-$(id -un)}"
DEST="${DEST:-}"
DEST_EXPECT_UUID="${DEST_EXPECT_UUID:-}"
SIMULATED=0
PRINT_CONFIG=0
VERIFY_PACKAGE=""
VERIFY_PACKAGE_ONLY=0
ENCRYPT=0
PASSPHRASE_FILE="${PACKAGE_PASSPHRASE_FILE:-}"
STAMP="${STAMP:-$(date +%Y%m%dT%H%M%S)}"
WORK="$NATIVE_STATE/p0-010b2a/$STAMP"
PACKAGE="$WORK/package"
RESTORE="$WORK/restore"
STAGING="$WORK/staging"
EVIDENCE="${EVIDENCE:-$NATIVE_STATE/evidence/p0-010b2b}"
# PostgreSQL unix-socket paths must stay under ~107 bytes; keep this short.
VERIFY_SOCKETS="${VERIFY_SOCKETS:-/tmp/logos-p0-010b2a-$STAMP}"
# This run's isolated cluster ownership flag; set only after we start it.
STARTED=0

blocked() { echo "BLOCKED: $*" >&2; exit 2; }
failed()  { echo "FAIL: $*" >&2; exit 1; }

REPO_ROOT="$(git -C "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)" rev-parse --show-toplevel 2>/dev/null || true)"

while [ $# -gt 0 ]; do
  case "$1" in
    --dest) DEST="${2:?}"; shift 2 ;;
    --dest-uuid) DEST_EXPECT_UUID="${2:?}"; shift 2 ;;
    --simulate) SIMULATED=1; shift ;;
    --encrypt) ENCRYPT=1; shift ;;
    --passphrase-file) PASSPHRASE_FILE="${2:?}"; shift 2 ;;
    --verify-package) VERIFY_PACKAGE="${2:?}"; shift 2 ;;
    --verify-package-only) VERIFY_PACKAGE="${2:?}"; VERIFY_PACKAGE_ONLY=1; shift 2 ;;
    --print-config) PRINT_CONFIG=1; shift ;;
    *) blocked "unknown argument: $1" ;;
  esac
done

for tool in psql pg_dump pg_dumpall pg_restore initdb pg_ctl pg_isready \
            sha256sum findmnt blkid lsblk realpath stat df du; do
  command -v "$tool" >/dev/null || blocked "required tool not found: $tool"
done
if [ "$ENCRYPT" = 1 ]; then
  for tool in gpg tar; do
    command -v "$tool" >/dev/null || blocked "encryption requires: $tool"
  done
fi

# Shared destination-package verification: fresh SHA-256 read from DIR, plus a
# file-set comparison against MANIFEST.sha256. Used by the full workflow, by
# --verify-package and by the negative tests.
verify_package_dir() {
  local dir="$1" tmp="$2" out
  [ -d "$dir" ] || { echo "FAIL: package directory not found: $dir" >&2; return 1; }
  [ -s "$dir/MANIFEST.sha256" ] || { echo "FAIL: no manifest in $dir" >&2; return 1; }
  mkdir -p "$tmp"
  ( cd "$dir" && while read -r _ f; do
      [ -f "$f" ] || { echo "missing file: $f" >&2; exit 1; }
      printf '%s  %s\n' "$(sha256sum "$f" | cut -d' ' -f1)" "$f"
    done < MANIFEST.sha256 ) | LC_ALL=C sort > "$tmp/recomputed.sha256" || return 1
  ( cd "$dir" && LC_ALL=C sort MANIFEST.sha256 ) > "$tmp/manifest.sorted"
  cmp -s "$tmp/recomputed.sha256" "$tmp/manifest.sorted" \
    || { echo "FAIL: manifest does not match the files in $dir" >&2; return 1; }
  ( cd "$dir" && find . -type f -printf '%P\n' \
      | grep -vE '^(MANIFEST\.sha256|MANIFEST\.verified\.sha256)$' | LC_ALL=C sort ) > "$tmp/files.txt"
  out="$(awk '{print $2}' "$tmp/manifest.sorted" | LC_ALL=C sort)"
  diff <(printf '%s\n' "$out") "$tmp/files.txt" >/dev/null \
    || { echo "FAIL: file set differs from the manifest in $dir" >&2; return 1; }
  return 0
}

# Integrity inventory for a verified package: entry count, object count, ledger
# and dump digest. Written to stdout and, when a path is given, to that file.
package_inventory() {
  local dir="$1" sink="${2:-}"
  {
    echo "package=$dir"
    echo "manifest_entries=$(wc -l < "$dir/MANIFEST.sha256" | tr -d ' ')"
    echo "object_files=$(find "$dir/objects" -type f 2>/dev/null | wc -l | tr -d ' ')"
    echo "package_bytes=$(du -sb "$dir" | cut -f1)"
    if [ -f "$dir/penpot-baseline.dump" ]; then
      echo "dump_sha256=$(sha256sum "$dir/penpot-baseline.dump" | cut -d' ' -f1)"
    fi
    if [ -s "$dir/migration-ledger.txt" ]; then
      echo "-- migration ledger --"
      sed -n '1,4p' "$dir/migration-ledger.txt"
    fi
  } | if [ -n "$sink" ]; then tee "$sink"; else cat; fi
}

if [ -n "$VERIFY_PACKAGE" ]; then
  VDIR="$NATIVE_STATE/p0-010b2b/verify-$STAMP"
  mkdir -p "$VDIR"
  if verify_package_dir "$VERIFY_PACKAGE" "$VDIR"; then
    if [ "$VERIFY_PACKAGE_ONLY" = 1 ]; then
      echo "VERIFIED: package manifest and file set match"
    else
      package_inventory "$VERIFY_PACKAGE" "$VDIR/inventory.txt"
      echo "VERIFIED: package manifest, file set and inventory match"
    fi
    exit 0
  fi
  echo "FAILED: package verification failed"
  exit 1
fi

resolve_assets_dir() {
  if [ -n "${ASSETS_DIR:-}" ]; then printf '%s' "${ASSETS_DIR%/}"; return 0; fi
  local pid found
  if command -v ss >/dev/null 2>&1; then
    pid="$(ss -ltnp 2>/dev/null | grep -E "[:.]${LIVE_HTTP_PORT}[[:space:]]" \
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
[ -n "$ASSETS_DIR" ] || blocked "cannot resolve the live object-storage directory; set ASSETS_DIR"
[ -d "$ASSETS_DIR" ] || blocked "object-storage directory not found: $ASSETS_DIR"

psql_live() { psql -A -F'|' "host=127.0.0.1 port=$LIVE_PORT dbname=$LIVE_DB user=$LIVE_USER" -v ON_ERROR_STOP=1 "$@"; }

LIVE_PGDATA="$(psql_live -tAc 'show data_directory')"
[ -d "$LIVE_PGDATA" ] || blocked "cannot resolve the live data directory"

device_of() { stat -c '%d' "$1" 2>/dev/null; }
LIVE_DB_DEV="$(device_of "$LIVE_PGDATA")"
ASSETS_DEV="$(device_of "$ASSETS_DIR")"

if [ "$SIMULATED" = 1 ]; then
  DEST="${DEST:-$NATIVE_STATE/p0-010b2a-simulated-dest}"
  mkdir -p "$DEST"
fi
[ -n "$DEST" ] || blocked "no destination given; set DEST/--dest or use --simulate"
[ -d "$DEST" ] || blocked "destination directory does not exist: $DEST"

DEST_MOUNT="$(findmnt -no SOURCE --target "$DEST" 2>/dev/null || true)"
DEST_FSTYPE="$(findmnt -no FSTYPE --target "$DEST" 2>/dev/null || true)"
DEST_DEV="$(device_of "$DEST")"
DEST_UUID=""
if [ -n "$DEST_MOUNT" ]; then
  DEST_UUID="$(lsblk -no UUID "$DEST_MOUNT" 2>/dev/null | head -n1 | tr -d ' ' || true)"
  [ -n "$DEST_UUID" ] || DEST_UUID="$(blkid -s UUID -o value "$DEST_MOUNT" 2>/dev/null | tr -d ' ' || true)"
fi

if [ "$PRINT_CONFIG" = 1 ]; then
  cat <<EOF
LIVE_PORT=$LIVE_PORT
LIVE_DB=$LIVE_DB
LIVE_PGDATA=$LIVE_PGDATA
LIVE_DB_DEV=$LIVE_DB_DEV
ASSETS_DIR=$ASSETS_DIR
ASSETS_DEV=$ASSETS_DEV
VERIFY_PORT=$VERIFY_PORT
DEST=$DEST
DEST_MOUNT=$DEST_MOUNT
DEST_FSTYPE=$DEST_FSTYPE
DEST_DEV=$DEST_DEV
DEST_UUID=$DEST_UUID
DEST_EXPECT_UUID=${DEST_EXPECT_UUID:-<unset>}
WORK=$WORK
SIMULATED=$SIMULATED
ENCRYPT=$ENCRYPT
PASSPHRASE_FILE=${PASSPHRASE_FILE:-<unset>}
EOF
  exit 0
fi

# --- safety: independence, identity, capacity, writability ------------------
mount_source() { findmnt -no SOURCE --target "$1" 2>/dev/null; }
disk_of() {
  # Resolve the parent disk of a block device so two partitions of the same
  # disk are treated as the same physical device.
  local dev="$1" parent
  parent="$(lsblk -no PKNAME "$dev" 2>/dev/null | head -n1 | tr -d ' ')"
  [ -n "$parent" ] && printf '%s' "$parent" || basename "$dev"
}

if [ "$SIMULATED" = 1 ]; then
  echo "== SIMULATED MODE: independence, identity and ancestry checks are skipped =="
else
  [ -n "$DEST_MOUNT" ] || blocked "destination is not a mount point: $DEST"
  case "$DEST_MOUNT" in
    /dev/*) : ;;
    *) blocked "destination source '$DEST_MOUNT' is not a physical block device" ;;
  esac
  case "$DEST_MOUNT" in
    /dev/loop*|/dev/ram*|/dev/zram*|/dev/dm-*)
      blocked "destination is a virtual device: $DEST_MOUNT" ;;
  esac
  case "$DEST_FSTYPE" in
    tmpfs|ramfs|devtmpfs|overlay|overlayfs|squashfs|autofs|iso9660|none|"")
      blocked "destination filesystem '$DEST_FSTYPE' is not independent storage" ;;
  esac

  # Anti-bypass: no symlinks, the destination must be its own mount root, and it
  # must not be a bind mount/subvolume that aliases another filesystem.
  [ ! -L "$DEST" ] || blocked "destination is a symlink: $DEST"
  DEST_REAL="$(realpath -e -- "$DEST" 2>/dev/null || true)"
  [ -n "$DEST_REAL" ] || blocked "cannot resolve destination path: $DEST"
  [ "$DEST_REAL" = "$DEST" ] || blocked "destination path contains a symlink: $DEST -> $DEST_REAL"
  DEST_TARGET="$(findmnt -no TARGET --target "$DEST" | tr -d ' ')"
  [ "$DEST_TARGET" = "$DEST_REAL" ] \
    || blocked "destination is not the mount root of its filesystem (target=$DEST_TARGET)"
  DEST_FSROOT="$(findmnt -no FSROOT --target "$DEST" | tr -d ' ')"
  [ "$DEST_FSROOT" = "/" ] \
    || blocked "destination is a bind mount or subvolume (fsroot=$DEST_FSROOT)"
  DEST_MAJMIN="$(findmnt -no 'MAJ:MIN' --target "$DEST" | tr -d ' ')"
  [ "$DEST_MAJMIN" = "$(lsblk -no 'MAJ:MIN' "$DEST_MOUNT" | head -n1 | tr -d ' ')" ] \
    || blocked "destination mount does not match its source device"

  # Physical ancestry: a different partition of the same disk is not a
  # different physical device.
  LIVE_SRC="$(mount_source "$LIVE_PGDATA")"
  ASSETS_SRC="$(mount_source "$ASSETS_DIR")"
  for src in "$LIVE_SRC" "$ASSETS_SRC"; do
    case "$src" in
      /dev/*) : ;;
      *) blocked "live data device '$src' is not a block device" ;;
    esac
  done
  LIVE_DISK="$(disk_of "$LIVE_SRC")"
  DEST_DISK="$(disk_of "$DEST_MOUNT")"
  # Test hook: prove the same-disk rejection without touching real storage.
  [ "${TEST_FORCE_SAME_DISK:-0}" = 1 ] && DEST_DISK="$LIVE_DISK"
  [ "$LIVE_DISK" != "$DEST_DISK" ] \
    || blocked "destination is on the same physical disk as the live database ($DEST_DISK)"
  [ "$DEST_DEV" != "$LIVE_DB_DEV" ] || blocked "destination is on the same filesystem as the live database"
  [ "$DEST_DEV" != "$ASSETS_DEV" ] || blocked "destination is on the same filesystem as the live object storage"
  case "$DEST" in
    "$LIVE_PGDATA"/*|"$ASSETS_DIR"/*)
      blocked "destination is inside a live data directory" ;;
  esac

  [ -n "$DEST_EXPECT_UUID" ] \
    || blocked "DEST_EXPECT_UUID is required for a real backup; the destination identity is unknown"
  [ "$DEST_UUID" = "$DEST_EXPECT_UUID" ] \
    || blocked "destination UUID '$DEST_UUID' does not match expected '$DEST_EXPECT_UUID'"
  echo "destination: mount=$DEST_MOUNT disk=$DEST_DISK uuid=$DEST_UUID fstype=$DEST_FSTYPE"
fi

PROBE="$DEST/.p0-010b2a-probe-$$"
( set -C; : > "$PROBE" ) 2>/dev/null || blocked "destination is not writable: $DEST"
python3 -c 'import os,sys; os.remove(sys.argv[1])' "$PROBE" 2>/dev/null || true

DB_BYTES="$(psql_live -tAc "select pg_database_size('$LIVE_DB')")"
OBJECT_BYTES="$(du -sb "$ASSETS_DIR" | cut -f1)"
REQUIRED_BYTES=$(( DB_BYTES * 2 + OBJECT_BYTES * 2 + 268435456 ))
# Test hook: force the capacity gate to fail without touching real storage.
[ -n "${REQUIRED_BYTES_OVERRIDE:-}" ] && REQUIRED_BYTES="$REQUIRED_BYTES_OVERRIDE"
FREE_BYTES="$(df -B1 --output=avail "$DEST" | tail -1 | tr -d ' ')"
[ "$FREE_BYTES" -ge "$REQUIRED_BYTES" ] \
  || blocked "destination free space $FREE_BYTES < required $REQUIRED_BYTES"
echo "capacity: required=$REQUIRED_BYTES free=$FREE_BYTES"

# FAT32 cannot hold files >= 4 GiB and stores no owner-only permissions.
if [ "$DEST_FSTYPE" = "vfat" ]; then
  echo "NOTE: destination filesystem is vfat; owner-only permissions are not"
  echo "      enforceable and files must stay below 4 GiB."
fi

find "$ASSETS_DIR" -type l | grep -q . \
  && blocked "object storage contains symlinks; the destination may not support them"

# --- encryption key custody --------------------------------------------------
if [ "$ENCRYPT" = 1 ]; then
  [ -n "$PASSPHRASE_FILE" ] \
    || blocked "encryption requires PACKAGE_PASSPHRASE_FILE/--passphrase-file"
  [ -f "$PASSPHRASE_FILE" ] || blocked "passphrase file not found: $PASSPHRASE_FILE"
  [ -s "$PASSPHRASE_FILE" ] || blocked "passphrase file is empty: $PASSPHRASE_FILE"
  PASS_REAL="$(realpath -e -- "$PASSPHRASE_FILE" 2>/dev/null || true)"
  [ -n "$PASS_REAL" ] || blocked "cannot resolve the passphrase file path"
  PASS_MODE="$(stat -c '%a' "$PASS_REAL")"
  case "$PASS_MODE" in
    600|400) : ;;
    *) blocked "passphrase file must be owner-only (got mode $PASS_MODE): $PASS_REAL" ;;
  esac
  if [ -n "$REPO_ROOT" ]; then
    case "$PASS_REAL" in
      "$REPO_ROOT"/*) blocked "passphrase file must not live inside the repository" ;;
    esac
  fi
  if [ "$SIMULATED" != 1 ]; then
    PASS_DEV="$(device_of "$PASS_REAL")"
    [ "$PASS_DEV" != "$DEST_DEV" ] \
      || blocked "passphrase file is on the backup destination device; keep key custody separate"
  fi
  echo "encryption: gpg AES256, passphrase file $PASS_REAL (contents never logged)"
fi

# --- isolated-cluster cleanup (installed before any start) -------------------
cleanup() {
  local rc=$?
  trap - EXIT INT TERM
  if [ "$STARTED" = 1 ]; then
    pg_ctl -D "$RESTORE/pgdata" -m fast -w -t 30 stop >/dev/null 2>&1 || true
  fi
  # The decrypted plaintext staging is NOT deleted here. Deleting a recovery
  # staging copy needs separate operator authorization (see section 6 of the
  # R1 report). The directory keeps mode 700 for the current user only; the
  # operator removes it by hand after the retention window.
  if [ -d "$STAGING" ]; then
    echo "retention: decrypted staging kept at $STAGING (mode 700); remove it manually after the retention window" >&2
  fi
  if [ "$STARTED" = 1 ]; then
    if (exec 3<>"/dev/tcp/127.0.0.1/$VERIFY_PORT") 2>/dev/null; then
      echo "WARN: isolated listener still open on port $VERIFY_PORT after cleanup" >&2
    else
      echo "cleanup: isolated cluster stopped; port $VERIFY_PORT closed"
    fi
  fi
  exit "$rc"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# step <n> <label>: announce a numbered step and honour the interrupt hook.
step() {
  local n="$1"; shift
  echo "== $n. $*"
  if [ "${TEST_INTERRUPT_STEP:-}" = "$n" ]; then
    echo "TEST_INTERRUPT_STEP=$n: raising TERM to simulate an interrupted run" >&2
    exit 143
  fi
}

# --- 1. build the recovery package (local staging) --------------------------
echo "== 1. build recovery package -> $PACKAGE"
mkdir -p "$PACKAGE" "$WORK"; chmod 700 "$WORK"
psql_live -c "select now(), pg_current_wal_lsn(), txid_current_snapshot()::text,
                     pg_database_size('$LIVE_DB');" > "$PACKAGE/recovery-point.txt"
psql_live -c "select count(*) steps, min(created_at) first_at, max(created_at) last_at,
                     md5(string_agg(module||'/'||step, ',' order by module, step)) ledger_hash
                from migrations;" > "$PACKAGE/migration-ledger.txt"
psql_live -tAc "select id from storage_object order by id;" > "$PACKAGE/storage-object-ids.txt"

pg_dump --format=custom --compress=6 --file="$PACKAGE/penpot-baseline.dump" \
        "postgresql://127.0.0.1:$LIVE_PORT/$LIVE_DB"
pg_dumpall --roles-only --no-role-passwords --host=127.0.0.1 --port="$LIVE_PORT" \
           --username="$ADMIN_USER" > "$PACKAGE/roles-no-passwords.sql"

# configuration inventory, values masked unless explicitly allowlisted
{
  echo "hostname=$(hostname)"
  echo "captured_at=$(date -Is)"
  echo "kernel=$(uname -r)"
  echo "live_pgdata=$LIVE_PGDATA"
  echo "live_db_device=$LIVE_DB_DEV"
  echo "object_storage=$ASSETS_DIR"
  echo "object_storage_device=$ASSETS_DEV"
  echo "nginx_conf=$NGINX_CONF sha256=$(sha256sum "$NGINX_CONF" 2>/dev/null | cut -d' ' -f1)"
  echo "-- listening services --"
  for p in 3449 6060 6061 5433 6380; do
    if (exec 3<>"/dev/tcp/127.0.0.1/$p") 2>/dev/null; then echo "port $p open"; else echo "port $p closed"; fi
  done
  echo "-- backend environment (explicit non-secret allowlist; all else masked) --"
  BPID="$(ss -ltnp 2>/dev/null | grep -E "[:.]${LIVE_HTTP_PORT}[[:space:]]" \
    | grep -o 'pid=[0-9]*' | head -n1 | cut -d= -f2 || true)"
  if [ -n "$BPID" ] && [ -r "/proc/$BPID/environ" ]; then
    while IFS= read -r kv; do
      name="${kv%%=*}"; value="${kv#*=}"
      case "$name" in
        PENPOT_FLAGS|PENPOT_HTTP_SERVER_PORT|PENPOT_HTTP_SERVER_HOST|\
        PENPOT_OBJECTS_STORAGE_BACKEND|PENPOT_OBJECTS_STORAGE_FS_DIRECTORY|\
        PENPOT_DATABASE_USERNAME|PENPOT_DELETION_DELAY|\
        PENPOT_MEDIA_MAX_FILE_SIZE|PENPOT_HTTP_SERVER_MAX_MULTIPART_BODY_SIZE|\
        PENPOT_USER_FEEDBACK_DESTINATION) printf '%s\n' "$name=$value" ;;
        *) printf '%s\n' "$name=***masked***" ;;
      esac
    done < <(tr '\0' '\n' < "/proc/$BPID/environ" | grep -E '^PENPOT_' | LC_ALL=C sort)
  else
    echo "backend environment unavailable"
  fi
} > "$PACKAGE/config-inventory.txt"

find "$ASSETS_DIR" -type f -exec sha256sum {} + | sed "s# $ASSETS_DIR/#|#" \
  | LC_ALL=C sort > "$PACKAGE/objects-live-before.sha256"
mkdir -p "$PACKAGE/objects"
cp -a "$ASSETS_DIR/." "$PACKAGE/objects/"
( cd "$PACKAGE/objects" && find . -type f -exec sha256sum {} + | sed 's# \./#|#' \
  | LC_ALL=C sort ) > "$PACKAGE/objects-copy.sha256"
find "$ASSETS_DIR" -type f -exec sha256sum {} + | sed "s# $ASSETS_DIR/#|#" \
  | LC_ALL=C sort > "$PACKAGE/objects-live-after.sha256"
cmp -s "$PACKAGE/objects-live-before.sha256" "$PACKAGE/objects-copy.sha256" \
  || failed "object-storage copy differs from the live directory"
cmp -s "$PACKAGE/objects-live-before.sha256" "$PACKAGE/objects-live-after.sha256" \
  || failed "object storage changed during the copy window (quiescence required)"

psql_live -q -f "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/p0-010a-inventory.sql" \
  > "$PACKAGE/inventory-live.txt"
chmod 600 "$PACKAGE"/*.dump "$PACKAGE"/*.sql "$PACKAGE"/*.sha256 "$PACKAGE"/*.txt 2>/dev/null || true

{
  echo "package=p0-010b2b-$STAMP"
  echo "captured_at=$(date -Is)"
  echo "origin=live 127.0.0.1:$LIVE_PORT/$LIVE_DB"
  echo "database_bytes=$DB_BYTES"
  echo "object_files=$(find "$ASSETS_DIR" -type f | wc -l)"
} > "$PACKAGE/PACKAGE.txt"
find "$PACKAGE" -type f -printf '%P\n' \
  | grep -vE '/?(MANIFEST\.sha256|MANIFEST\.verified\.sha256)$' \
  | LC_ALL=C sort > "$WORK/files.txt"
while read -r f; do printf '%s  %s\n' "$(sha256sum "$PACKAGE/$f" | cut -d' ' -f1)" "$f"; done \
  < "$WORK/files.txt" > "$PACKAGE/MANIFEST.sha256"
echo "manifest entries: $(wc -l < "$PACKAGE/MANIFEST.sha256")"

if [ "$ENCRYPT" = 1 ]; then
  # --- 2e. encrypt, transfer only the archive, verify, then decrypt -----------
  step 2e "encrypt + transfer archive -> $DEST/logos-p0-010b2b/$STAMP"
  mkdir -p "$DEST/logos-p0-010b2b" || blocked "cannot create the destination parent directory"
  DEST_ARCHIVE_DIR="$DEST/logos-p0-010b2b/$STAMP"
  mkdir "$DEST_ARCHIVE_DIR" \
    || blocked "refusing to overwrite an existing archive directory: $DEST_ARCHIVE_DIR"
  ARCHIVE_NAME="logos-p0-010b2b-$STAMP.tar.gpg"
  mkdir -p "$WORK/gnupg"; chmod 700 "$WORK/gnupg"
  tar -C "$WORK" -cf "$WORK/package.tar" package
  GNUPGHOME="$WORK/gnupg" gpg --batch --yes --pinentry-mode loopback \
    --symmetric --cipher-algo AES256 --passphrase-file "$PASSPHRASE_FILE" \
    --output "$WORK/$ARCHIVE_NAME" "$WORK/package.tar" 2> "$WORK/gpg-encrypt.log"
  ARCHIVE_SHA="$(sha256sum "$WORK/$ARCHIVE_NAME" | cut -d' ' -f1)"
  printf '%s  %s\n' "$ARCHIVE_SHA" "$ARCHIVE_NAME" > "$WORK/$ARCHIVE_NAME.sha256"
  python3 -c 'import os,sys; os.remove(sys.argv[1])' "$WORK/package.tar"
  cp -a "$WORK/$ARCHIVE_NAME" "$WORK/$ARCHIVE_NAME.sha256" "$DEST_ARCHIVE_DIR/"
  # Verify after transfer: fresh hash read back from the destination.
  DEST_SHA="$(sha256sum "$DEST_ARCHIVE_DIR/$ARCHIVE_NAME" | cut -d' ' -f1)"
  [ "$DEST_SHA" = "$ARCHIVE_SHA" ] || failed "encrypted archive hash differs after transfer"
  ( cd "$DEST_ARCHIVE_DIR" && sha256sum -c "$ARCHIVE_NAME.sha256" >/dev/null ) \
    || failed "encrypted archive checksum file does not match after transfer"
  echo "archive: $DEST_ARCHIVE_DIR/$ARCHIVE_NAME sha256=$ARCHIVE_SHA"

  step 4e "decrypt archive into isolated staging"
  mkdir -p "$STAGING"; chmod 700 "$STAGING"
  GNUPGHOME="$WORK/gnupg" gpg --batch --yes --pinentry-mode loopback --decrypt \
    --passphrase-file "$PASSPHRASE_FILE" \
    --output "$STAGING/package.tar" "$DEST_ARCHIVE_DIR/$ARCHIVE_NAME" 2> "$WORK/gpg-decrypt.log"
  tar -C "$STAGING" -xf "$STAGING/package.tar"
  python3 -c 'import os,sys; os.remove(sys.argv[1])' "$STAGING/package.tar"
  verify_package_dir "$STAGING/package" "$WORK/decrypt-verify" \
    || failed "decrypted package failed manifest verification"
  echo "decrypted package verified: $STAGING/package"
  READBACK="$STAGING/package"
else
  # --- 2. copy to the independent destination ---------------------------------
  step 2 "copy package -> $DEST/logos-p0-010b2a/$STAMP"
  DEST_PACKAGE="$DEST/logos-p0-010b2a/$STAMP"
  mkdir -p "$DEST/logos-p0-010b2a" \
    || blocked "cannot create the destination parent directory"
  mkdir "$DEST_PACKAGE" \
    || blocked "refusing to overwrite an existing package directory: $DEST_PACKAGE"
  cp -a "$PACKAGE/." "$DEST_PACKAGE/"

  # --- 3. verify the destination copy with fresh hashes -----------------------
  step 3 "verify destination copy (fresh SHA-256 read back)"
  verify_package_dir "$DEST_PACKAGE" "$WORK/dest-verify" \
    || failed "destination copy failed package verification"
  cmp -s "$WORK/dest-verify/manifest.sorted" \
      <(cd "$PACKAGE" && LC_ALL=C sort MANIFEST.sha256) \
    || failed "destination manifest differs from the local manifest"
  cp -a "$DEST_PACKAGE/MANIFEST.sha256" "$DEST_PACKAGE/MANIFEST.verified.sha256"

  # --- 4. read back from the destination into isolated staging ----------------
  step 4 "read back from the destination"
  READBACK="$WORK/readback"
  mkdir -p "$READBACK"
  cp -a "$DEST_PACKAGE/." "$READBACK/"
  ( cd "$READBACK" && sha256sum -c MANIFEST.sha256 >/dev/null ) \
    || failed "read-back from the destination failed the manifest check"
fi

# --- 5. restore into isolated PostgreSQL and object storage -----------------
step 5 "restore into an isolated cluster on port $VERIFY_PORT"
( exec 3<>"/dev/tcp/127.0.0.1/$VERIFY_PORT" ) 2>/dev/null \
  && blocked "verification port $VERIFY_PORT is already in use"
mkdir -p "$RESTORE" "$VERIFY_SOCKETS"
initdb -D "$RESTORE/pgdata" -U "$ADMIN_USER" -E UTF8 --locale=C.UTF-8 --auth=trust \
  > "$RESTORE/initdb.log" 2>&1
cat >> "$RESTORE/pgdata/postgresql.conf" <<EOF
listen_addresses = '127.0.0.1'
port = $VERIFY_PORT
unix_socket_directories = '$VERIFY_SOCKETS'
EOF
pg_ctl -D "$RESTORE/pgdata" -l "$RESTORE/startup.log" -w -t 30 start
# From here the cluster is owned by this run and the EXIT trap will stop it.
STARTED=1

psql "host=127.0.0.1 port=$VERIFY_PORT dbname=postgres user=$ADMIN_USER" -v ON_ERROR_STOP=1 -q -c \
  "CREATE ROLE penpot SUPERUSER INHERIT CREATEROLE CREATEDB LOGIN NOREPLICATION NOBYPASSRLS;"
psql "host=127.0.0.1 port=$VERIFY_PORT dbname=postgres user=$ADMIN_USER" -v ON_ERROR_STOP=1 -q -c \
  "CREATE DATABASE penpot_restore OWNER penpot ENCODING 'UTF8' LC_COLLATE 'C.UTF-8' LC_CTYPE 'C.UTF-8' TEMPLATE template0;"
pg_restore --exit-on-error --no-owner --role=penpot \
  -d "postgresql://127.0.0.1:$VERIFY_PORT/penpot_restore?user=$ADMIN_USER" \
  "$READBACK/penpot-baseline.dump" > "$RESTORE/pg_restore.log" 2>&1
mkdir -p "$RESTORE/objects"
cp -a "$READBACK/objects/." "$RESTORE/objects/"

# --- 6. compare -------------------------------------------------------------
step 6 "compare live against the restored copy"
psql "host=127.0.0.1 port=$VERIFY_PORT dbname=penpot_restore user=$ADMIN_USER" -q \
  -f "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/p0-010a-inventory.sql" > "$RESTORE/inventory-restored.txt"
grep -v '^identity|' "$PACKAGE/inventory-live.txt" > "$WORK/inv-live.norm"
grep -v '^identity|' "$RESTORE/inventory-restored.txt" > "$WORK/inv-restored.norm"
diff "$WORK/inv-live.norm" "$WORK/inv-restored.norm" > "$WORK/inventory.diff" || true
[ ! -s "$WORK/inventory.diff" ] || failed "restored inventory differs (see $WORK/inventory.diff)"

LEDGER_LIVE="$(psql_live -tAc 'select count(*) from migrations')"
LEDGER_RESTORED="$(psql "host=127.0.0.1 port=$VERIFY_PORT dbname=penpot_restore user=$ADMIN_USER" -tAc 'select count(*) from migrations')"
[ "$LEDGER_LIVE" = "$LEDGER_RESTORED" ] \
  || failed "migration ledger differs: live=$LEDGER_LIVE restored=$LEDGER_RESTORED"

# Explicit per-file payload digest check across the restore boundary.
PAYLOAD_LIVE="$(psql_live -tAc "select coalesce(md5(string_agg(id::text || coalesce(encode(data,'hex'),''), '' order by id)), 'empty') from file_data")"
PAYLOAD_RESTORED="$(psql "host=127.0.0.1 port=$VERIFY_PORT dbname=penpot_restore user=$ADMIN_USER" -tAc "select coalesce(md5(string_agg(id::text || coalesce(encode(data,'hex'),''), '' order by id)), 'empty') from file_data")"
[ "$PAYLOAD_LIVE" = "$PAYLOAD_RESTORED" ] \
  || failed "file_data payload digest differs: live=$PAYLOAD_LIVE restored=$PAYLOAD_RESTORED"

MISSING=0
while read -r id; do
  [ -z "$id" ] && continue
  hex="${id//-/}"
  path="$RESTORE/objects/${hex:0:2}/${hex:2:2}/${hex:4}"
  [ -f "$path" ] || { echo "missing object: $id"; MISSING=$((MISSING+1)); }
done < "$READBACK/storage-object-ids.txt"
[ "$MISSING" = 0 ] || failed "$MISSING storage objects missing from the restored object store"

# Storage references: every live thumbnail/photo object id must resolve too.
psql_live -tAc "select media_id::text from file_thumbnail where media_id is not null
                union select photo_id::text from profile where photo_id is not null
                union select photo_id::text from team where photo_id is not null
                order by 1;" > "$WORK/referenced-object-ids.txt"
REF_MISSING=0
while read -r id; do
  [ -z "$id" ] && continue
  hex="${id//-/}"
  path="$RESTORE/objects/${hex:0:2}/${hex:2:2}/${hex:4}"
  [ -f "$path" ] || { echo "missing referenced object: $id"; REF_MISSING=$((REF_MISSING+1)); }
done < "$WORK/referenced-object-ids.txt"
[ "$REF_MISSING" = 0 ] || failed "$REF_MISSING referenced storage objects missing"

echo "ledger: live=$LEDGER_LIVE restored=$LEDGER_RESTORED"
echo "objects verified: $(wc -l < "$READBACK/storage-object-ids.txt") ($(wc -l < "$WORK/referenced-object-ids.txt") directly referenced)"
echo "file_data payload digest: $PAYLOAD_LIVE"
echo "package : ${DEST_PACKAGE:-$DEST_ARCHIVE_DIR/$ARCHIVE_NAME}"
echo "restore : $RESTORE"

mkdir -p "$EVIDENCE"
{
  echo "stamp=$STAMP"
  echo "mode=$([ "$ENCRYPT" = 1 ] && echo encrypted || echo plain)"
  echo "ledger_live=$LEDGER_LIVE"
  echo "objects=$(wc -l < "$READBACK/storage-object-ids.txt")"
  echo "referenced_objects=$(wc -l < "$WORK/referenced-object-ids.txt")"
  echo "file_data_payload_digest=$PAYLOAD_LIVE"
  echo "package=${DEST_PACKAGE:-$DEST_ARCHIVE_DIR/$ARCHIVE_NAME}"
  echo "restore=$RESTORE"
} > "$EVIDENCE/last-verify-$STAMP.txt"

if [ "$SIMULATED" = 1 ]; then
  echo "SIMULATED: workflow completed on a same-device destination; NOT an independent-backup PASS"
  exit 20
fi
echo "VERIFIED: independent recovery package and restore rehearsal passed"
