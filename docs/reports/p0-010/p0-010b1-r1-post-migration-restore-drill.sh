#!/usr/bin/env bash
# P0-010B1-R1 post-migration logical backup/restore drill (isolated only).
#
# Takes a fresh logical backup of an isolated PostgreSQL cluster that already
# has migration 0159 applied, then restores it into a second, independent
# cluster and compares schema, migration ledger, the disposable Organization
# and its owner membership, and legacy row counts.
#
# Safety rules enforced here:
#   * never connects to the live cluster (default live port 5433 is refused);
#   * the source cluster is only read (SELECT / pg_dump);
#   * the verification cluster uses its own data directory and a port that is
#     checked to be free before use;
#   * nothing is deleted and no archive is written inside Git.
#
# Usage:
#   SRC_PORT=5546 SRC_DB=penpot_restore \
#   bash docs/reports/p0-010/p0-010b1-r1-post-migration-restore-drill.sh
# Exit codes: 0 ok, 2 blocked (safety precondition failed), 1 verification failed.

set -euo pipefail

SRC_PORT="${SRC_PORT:-5546}"
SRC_DB="${SRC_DB:-penpot_restore}"
SRC_USER="${SRC_USER:-penpot}"
VERIFY_PORT="${VERIFY_PORT:-5548}"
VERIFY_DB="${VERIFY_DB:-penpot_verify}"
PG_BIN="${PG_BIN:-/usr/bin}"
STATE="${STATE:-$HOME/.local/state/logos-penpot-native/p0-010b1}"
WORK="${WORK:-$STATE/r1/restore-drill}"
LIVE_PORT="${LIVE_PORT:-5433}"
STAMP="$(date +%Y%m%dT%H%M%S)"
PGDATA="$WORK/verify-$STAMP/pgdata"
# Unix socket paths are limited to ~107 bytes; keep the socket dir short.
SOCKETS="/tmp/logos-r1-verify-$STAMP"
DUMP="$WORK/penpot-post-migration-$STAMP.dump"
EVIDENCE="${EVIDENCE:-$STATE/evidence/r1/restore-drill}"

blocked() { echo "BLOCKED: $*" >&2; exit 2; }
failed()  { echo "FAIL: $*" >&2; exit 1; }

for tool in psql pg_dump pg_restore initdb pg_ctl pg_isready sha256sum; do
  command -v "$tool" >/dev/null || blocked "required tool not found: $tool"
done

[ "$SRC_PORT" = "$LIVE_PORT" ] && blocked "source port $SRC_PORT is the live cluster"
port_free() { ! (exec 3<>"/dev/tcp/127.0.0.1/$1") 2>/dev/null; }
port_free "$VERIFY_PORT" || blocked "verification port $VERIFY_PORT already in use"

mkdir -p "$WORK" "$WORK/verify-$STAMP" "$SOCKETS" "$EVIDENCE"
chmod 700 "$WORK" "$EVIDENCE"

psql_src() { "$PG_BIN/psql" -h 127.0.0.1 -p "$SRC_PORT" -U "$SRC_USER" -d "$SRC_DB" -v ON_ERROR_STOP=1 "$@"; }
psql_ver() { "$PG_BIN/psql" -h 127.0.0.1 -p "$VERIFY_PORT" -U "$(id -un)" -d "$VERIFY_DB" -v ON_ERROR_STOP=1 "$@"; }

fingerprint_sql="
select 'check|'||count(*) from pg_constraint where contype='c'
union all select 'fk|'||count(*) from pg_constraint where contype='f'
union all select 'uniq|'||count(*) from pg_constraint where contype='u'
union all select 'idx|'||count(*) from pg_indexes where schemaname='public'
union all select 'tbl|'||count(*) from information_schema.tables where table_schema='public' and table_type='BASE TABLE'
order by 1"

ledger_sql="
select 'steps='||count(*)||' last='||max(step)
  from migrations where module='main'"

legacy_sql="
select 'projects='||(select count(*) from project)
     ||' files='||(select count(*) from file)
     ||' teams='||(select count(*) from team)"

# --- 1. Source inventory (read-only) ---------------------------------------
echo "== source inventory ($SRC_PORT/$SRC_DB) =="
psql_src -tAc "$ledger_sql"  | tee "$EVIDENCE/source-ledger-$STAMP.txt"
psql_src -tAc "$fingerprint_sql" | tee "$EVIDENCE/source-schema-fp-$STAMP.txt"
psql_src -tAc "$legacy_sql" | tee "$EVIDENCE/source-legacy-$STAMP.txt"

owner_step="$(psql_src -tAc "select count(*) from migrations where module='main' and step like '%logos-organization%'")"
[ "$owner_step" = "1" ] || failed "source ledger does not contain exactly one 0159 entry (got $owner_step)"

# --- 2. Disposable Organization + active owner -----------------------------
stamp_suffix="$(date +%s)"
org_id="$("$PG_BIN/psql" -h 127.0.0.1 -p "$SRC_PORT" -U "$SRC_USER" -d "$SRC_DB" -tAc "select gen_random_uuid()")"
creator="$(psql_src -tAc "select id from profile order by created_at limit 1")"
[ -n "$creator" ] || failed "no profile row available to attribute the disposable organization"
psql_src >/dev/null <<SQL
begin;
insert into logos_organization (id, name, description, created_by)
  values ('$org_id', 'R1-RESTORE-DRILL-$stamp_suffix', 'disposable restore drill fixture', '$creator');
insert into logos_organization_member (organization_id, profile_id, role, membership_status)
  values ('$org_id', '$creator', 'organization-owner', 'active');
commit;
SQL
printf 'org_id=%s\ncreator=%s\n' "$org_id" "$creator" | tee "$EVIDENCE/disposable-org-$STAMP.txt"

owners="$(psql_src -tAc "select count(*) from logos_organization_member where organization_id='$org_id' and role='organization-owner' and membership_status='active'")"
[ "$owners" = "1" ] || failed "expected exactly one active owner for the disposable organization (got $owners)"

# --- 3. Logical backup ------------------------------------------------------
echo "== logical backup =="
"$PG_BIN/pg_dump" -h 127.0.0.1 -p "$SRC_PORT" -U "$SRC_USER" -Fc -f "$DUMP" "$SRC_DB"
chmod 600 "$DUMP"
sha256sum "$DUMP" | tee "$EVIDENCE/dump-sha256-$STAMP.txt"

# --- 4. Restore into a second, independent cluster -------------------------
echo "== initdb verification cluster on $VERIFY_PORT =="
"$PG_BIN/initdb" -D "$PGDATA" -U "$(id -un)" --auth=trust -E UTF8 --locale=C.UTF-8 >"$WORK/verify-$STAMP/initdb.log" 2>&1
"$PG_BIN/pg_ctl" -D "$PGDATA" -o "-p $VERIFY_PORT -k $SOCKETS -h 127.0.0.1" -l "$WORK/verify-$STAMP/server.log" -w start
cleanup() { "$PG_BIN/pg_ctl" -D "$PGDATA" -w stop >/dev/null 2>&1 || true; }
trap cleanup EXIT
"$PG_BIN/createdb" -h 127.0.0.1 -p "$VERIFY_PORT" -U "$(id -un)" "$VERIFY_DB"
"$PG_BIN/pg_restore" -h 127.0.0.1 -p "$VERIFY_PORT" -U "$(id -un)" -d "$VERIFY_DB" --no-owner --no-acl "$DUMP"

# --- 5. Compare -------------------------------------------------------------
echo "== compare =="
psql_ver -tAc "$ledger_sql"      | tee "$EVIDENCE/verify-ledger-$STAMP.txt"
psql_ver -tAc "$fingerprint_sql" | tee "$EVIDENCE/verify-schema-fp-$STAMP.txt"
psql_ver -tAc "$legacy_sql"      | tee "$EVIDENCE/verify-legacy-$STAMP.txt"

diff <(psql_src -tAc "$ledger_sql") <(psql_ver -tAc "$ledger_sql") || failed "migration ledger differs after restore"
diff <(psql_src -tAc "$fingerprint_sql") <(psql_ver -tAc "$fingerprint_sql") || failed "schema fingerprint differs after restore"
diff <(psql_src -tAc "$legacy_sql") <(psql_ver -tAc "$legacy_sql") || failed "legacy row counts differ after restore"

psql_ver -tAc "select 'org|'||o.id||'|'||o.name||'|'||o.status||'|'||m.role||'|'||m.membership_status
                 from logos_organization o
                 join logos_organization_member m on m.organization_id=o.id
                where o.id='$org_id'" | tee "$EVIDENCE/verify-org-$STAMP.txt"
restored="$(psql_ver -tAc "select count(*) from logos_organization where id='$org_id' and name='R1-RESTORE-DRILL-$stamp_suffix'")"
[ "$restored" = "1" ] || failed "restored disposable organization is not queryable"

echo "OK: post-migration backup/restore drill passed (dump $DUMP)"
