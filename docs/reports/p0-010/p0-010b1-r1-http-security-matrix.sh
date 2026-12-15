#!/usr/bin/env bash
# Logos P0-010B1-R1 — real HTTP/RPC authorization matrix.
#
# Talks to the isolated runtime over the real HTTP boundary (never the live
# services). Credentials are supplied through the environment so no secret is
# stored in the repository.
#
#   MATRIX_ORIGIN          isolated proxy for the feature-on runtime (default 4477)
#   MATRIX_ORIGIN_OFF      isolated backend for the feature-off runtime (default 6072)
#   MATRIX_USER_A_EMAIL / MATRIX_USER_A_PASSWORD
#   MATRIX_USER_B_EMAIL / MATRIX_USER_B_PASSWORD
#   MATRIX_PG              psql connection string for the isolated database
#
# Exit codes: 0 all checks pass, 1 one or more checks failed.
set -uo pipefail

ORIGIN="${MATRIX_ORIGIN:-http://127.0.0.1:4477}"
ORIGIN_OFF="${MATRIX_ORIGIN_OFF:-http://127.0.0.1:6072}"
: "${MATRIX_USER_A_EMAIL:?MATRIX_USER_A_EMAIL is required}"
: "${MATRIX_USER_A_PASSWORD:?MATRIX_USER_A_PASSWORD is required}"
: "${MATRIX_USER_B_EMAIL:?MATRIX_USER_B_EMAIL is required}"
: "${MATRIX_USER_B_PASSWORD:?MATRIX_USER_B_PASSWORD is required}"
PG="${MATRIX_PG:-postgresql://127.0.0.1:5544/penpot_restore?user=navidrezadoost}"
OUT="${MATRIX_OUT:-/tmp/p0-010b1-r1-http-matrix}"

FAILS=0
STAMP="$(date +%s)"
mkdir -p "$OUT"

note()  { printf '%s\n' "$*" | tee -a "$OUT/matrix.log" >/dev/null; }
pass()  { printf 'PASS  %-38s %s\n' "$1" "$2" | tee -a "$OUT/matrix.log"; }
fail()  { printf 'FAIL  %-38s %s\n' "$1" "$2" | tee -a "$OUT/matrix.log"; FAILS=$((FAILS + 1)); }

# rpc ORIGIN JAR CMD DATA BODYFILE -> prints the HTTP status
rpc() {
  local origin="$1" jar="$2" cmd="$3" data="$4" body="$5" args
  args=(-s -o "$body" -w '%{http_code}' -X POST "$origin/api/rpc/command/$cmd"
        -H 'content-type: application/json'
        -H 'accept: application/json')
  [ -n "$jar" ] && args+=(-b "$jar")
  curl "${args[@]}" --data "$data"
}

login() { # ORIGIN JAR EMAIL PASSWORD -> status
  local origin="$1" jar="$2" email="$3" password="$4"
  curl -s -o "$OUT/login-$(basename "$jar").json" -w '%{http_code}' \
       -c "$jar" -X POST "$origin/api/rpc/command/login-with-password" \
       -H 'content-type: application/json' -H 'accept: application/json' \
       --data "$(jq -cn --arg e "$email" --arg p "$password" '{email:$e,password:$p}')"
}

expect_status() { # LABEL EXPECTED ACTUAL
  if [ "$2" = "$3" ]; then pass "$1" "HTTP $3"; else fail "$1" "expected HTTP $2, got $3"; fi
}

expect_code() { # LABEL EXPECTED BODYFILE
  local got
  got="$(jq -r '.code // "none"' "$3" 2>/dev/null)"
  if [ "$2" = "$got" ]; then pass "$1" "code=$got"; else fail "$1" "expected code=$2, got code=$got"; fi
}

expect_contains() { # LABEL HAYSTACKFILE NEEDLE
  if grep -qF -- "$3" "$2"; then pass "$1" "found '$3'"; else fail "$1" "missing '$3'"; fi
}

expect_not_contains() { # LABEL HAYSTACKFILE NEEDLE
  if grep -qF -- "$3" "$2"; then fail "$1" "unexpected '$3'"; else pass "$1" "absent '$3'"; fi
}

psql_iso() { command psql "$PG" -Atc "$1"; }

note "== P0-010B1-R1 HTTP matrix  origin=$ORIGIN  off=$ORIGIN_OFF  stamp=$STAMP"

# --- Unauthenticated access -------------------------------------------------
s="$(rpc "$ORIGIN" "" create-logos-organization "{\"name\":\"Anon-$STAMP\"}" "$OUT/anon-create.json")"
expect_status "unauthenticated create denied" 401 "$s"
s="$(rpc "$ORIGIN" "" get-logos-organizations '{}' "$OUT/anon-list.json")"
expect_status "unauthenticated list denied" 401 "$s"

# --- Authenticated sessions -------------------------------------------------
s="$(login "$ORIGIN" "$OUT/jar-a.txt" "$MATRIX_USER_A_EMAIL" "$MATRIX_USER_A_PASSWORD")"
expect_status "authenticate user A" 200 "$s"
s="$(login "$ORIGIN" "$OUT/jar-b.txt" "$MATRIX_USER_B_EMAIL" "$MATRIX_USER_B_PASSWORD")"
expect_status "authenticate user B" 200 "$s"

# --- Create as A, list scoping ---------------------------------------------
NAME_A="P0-010B1-R1-HTTP-$STAMP-A"
s="$(rpc "$ORIGIN" "$OUT/jar-a.txt" create-logos-organization "{\"name\":\"$NAME_A\"}" "$OUT/a-create.json")"
expect_status "user A creates an organization" 200 "$s"
ORG_A="$(jq -r '.id // empty' "$OUT/a-create.json")"
if [ -n "$ORG_A" ]; then pass "created UUID returned" "$ORG_A"; else fail "created UUID returned" "no id"; fi

s="$(rpc "$ORIGIN" "$OUT/jar-a.txt" get-logos-organizations '{}' "$OUT/a-list.json")"
expect_status "user A lists own organizations" 200 "$s"
expect_contains "A list includes own org" "$OUT/a-list.json" "$ORG_A"

s="$(rpc "$ORIGIN" "$OUT/jar-b.txt" get-logos-organizations '{}' "$OUT/b-list.json")"
expect_status "user B lists own organizations" 200 "$s"
expect_not_contains "B list excludes A's org" "$OUT/b-list.json" "$ORG_A"

# --- Forged parameters ------------------------------------------------------
for spec in "forged-role:{\"name\":\"F-$STAMP\",\"role\":\"organization-owner\"}" \
            "forged-owner:{\"name\":\"F-$STAMP\",\"owner-id\":\"00000000-0000-0000-0000-000000000000\"}" \
            "forged-creator:{\"name\":\"F-$STAMP\",\"creator-id\":\"00000000-0000-0000-0000-000000000000\"}" \
            "forged-perms:{\"name\":\"F-$STAMP\",\"permissions\":[\"all\"]}"; do
  label="${spec%%:*}"; data="${spec#*:}"
  s="$(rpc "$ORIGIN" "$OUT/jar-a.txt" create-logos-organization "$data" "$OUT/$label.json")"
  expect_status "create rejects $label" 400 "$s"
done

s="$(rpc "$ORIGIN" "$OUT/jar-a.txt" get-logos-organizations '{"profile-id":"00000000-0000-0000-0000-000000000000"}' "$OUT/list-forged.json")"
expect_status "list rejects forged identity" 400 "$s"
expect_code "list forged identity is params-validation" params-validation "$OUT/list-forged.json"
expect_not_contains "list error leaks no org id" "$OUT/list-forged.json" "$ORG_A"

# --- Invalid payloads -------------------------------------------------------
s="$(rpc "$ORIGIN" "$OUT/jar-a.txt" create-logos-organization "{\"name\":\"   \"}" "$OUT/blank.json")"
expect_status "blank name rejected" 400 "$s"
expect_code "blank name is invalid-name" invalid-name "$OUT/blank.json"

s="$(rpc "$ORIGIN" "$OUT/jar-a.txt" create-logos-organization "$(jq -cn --arg n "$(printf 'x%.0s' $(seq 1 200))" '{name:$n}')" "$OUT/oversized-name.json")"
expect_status "oversized name rejected" 400 "$s"
expect_code "oversized name is params-validation" params-validation "$OUT/oversized-name.json"

s="$(rpc "$ORIGIN" "$OUT/jar-a.txt" create-logos-organization "$(jq -cn --arg n "P0-010B1-R1-HTTP-$STAMP-OD" --arg d "$(printf 'd%.0s' $(seq 1 2100))" '{name:$n,description:$d}')" "$OUT/oversized-desc.json")"
expect_status "oversized description rejected" 400 "$s"
expect_code "oversized description is params-validation" params-validation "$OUT/oversized-desc.json"

# Empty/blank description is accepted and stored as NULL.
NAME_ED="P0-010B1-R1-HTTP-$STAMP-ED"
s="$(rpc "$ORIGIN" "$OUT/jar-a.txt" create-logos-organization "{\"name\":\"$NAME_ED\",\"description\":\"   \"}" "$OUT/empty-desc.json")"
expect_status "blank description accepted" 200 "$s"
ED_ID="$(jq -r '.id // empty' "$OUT/empty-desc.json")"
ed_db="$(psql_iso "select coalesce(description,'<null>') from logos_organization where id='$ED_ID'")"
if [ "$ed_db" = "<null>" ]; then pass "blank description stored as NULL" "NULL"; else fail "blank description stored as NULL" "got '$ed_db'"; fi

# --- Database effects of rejected requests ----------------------------------
bad_rows="$(psql_iso "select count(*) from logos_organization where name like 'F-$STAMP%' or name like 'Anon-$STAMP%'")"
if [ "$bad_rows" = "0" ]; then pass "rejected creates persisted nothing" "0 rows"; else fail "rejected creates persisted nothing" "$bad_rows rows"; fi

# --- Membership / organization status filtering -----------------------------
A_PROFILE="$(psql_iso "select id from profile where email='$MATRIX_USER_A_EMAIL'")"
psql_iso "update logos_organization_member set membership_status='disabled' where organization_id='$ORG_A' and profile_id='$A_PROFILE'" >/dev/null
s="$(rpc "$ORIGIN" "$OUT/jar-a.txt" get-logos-organizations '{}' "$OUT/a-list-disabled.json")"
expect_status "list works with disabled membership" 200 "$s"
expect_not_contains "disabled membership omitted" "$OUT/a-list-disabled.json" "$ORG_A"
psql_iso "update logos_organization_member set membership_status='active' where organization_id='$ORG_A' and profile_id='$A_PROFILE'" >/dev/null

psql_iso "update logos_organization set status='disabled' where id='$ORG_A'" >/dev/null
s="$(rpc "$ORIGIN" "$OUT/jar-a.txt" get-logos-organizations '{}' "$OUT/a-list-disabled-org.json")"
expect_status "list works with disabled organization" 200 "$s"
expect_not_contains "disabled organization omitted" "$OUT/a-list-disabled-org.json" "$ORG_A"
psql_iso "update logos_organization set status='active' where id='$ORG_A'" >/dev/null

# --- Feature flag OFF -------------------------------------------------------
s="$(login "$ORIGIN_OFF" "$OUT/jar-a-off.txt" "$MATRIX_USER_A_EMAIL" "$MATRIX_USER_A_PASSWORD")"
expect_status "authenticate user A on feature-off runtime" 200 "$s"
s="$(rpc "$ORIGIN_OFF" "$OUT/jar-a-off.txt" get-logos-organizations '{}' "$OUT/off-list.json")"
expect_status "feature-off list denied" 400 "$s"
expect_code "feature-off list is feature-disabled" feature-disabled "$OUT/off-list.json"
s="$(rpc "$ORIGIN_OFF" "$OUT/jar-a-off.txt" create-logos-organization "{\"name\":\"Off-$STAMP\"}" "$OUT/off-create.json")"
expect_status "feature-off create denied" 400 "$s"
expect_code "feature-off create is feature-disabled" feature-disabled "$OUT/off-create.json"
off_rows="$(psql_iso "select count(*) from logos_organization where name='Off-$STAMP'")"
if [ "$off_rows" = "0" ]; then pass "feature-off created nothing" "0 rows"; else fail "feature-off created nothing" "$off_rows rows"; fi

note "== summary: $FAILS failure(s)"
[ "$FAILS" = "0" ]
