#!/usr/bin/env bash
# P0-010B2B object-storage consistency proof (isolated environment only).
#
# Proves the pre-deployment checkpoint protocol against the isolated Penpot
# object store: copy the store while hashing it before and after, and fail
# closed if the store changed during the copy window (a DB snapshot may then
# reference a payload that moved or vanished). Then resolve every
# storage_object id to a real file in the copied store.
#
# This script only ever touches the isolated store. It never touches the live
# runtime under $HOME/.local/share/logos-penpot-native.
#
# Usage:
#   bash docs/reports/p0-010/p0-010b2b-consistency-proof.sh quiesced
#   bash docs/reports/p0-010/p0-010b2b-consistency-proof.sh drift-delete
#   bash docs/reports/p0-010/p0-010b2b-consistency-proof.sh drift-add
# Exit codes: 0 consistent, 1 drift detected (fail closed), 2 blocked.
set -euo pipefail

MODE="${1:-quiesced}"
ISO_STATE="${ISO_STATE:-$HOME/.local/state/logos-penpot-native/p0-010b1/iso}"
SRC="${ISO_SRC:-$ISO_STATE/objects}"
ISO_PG_PORT="${ISO_PG_PORT:-5544}"
ISO_PG_USER="${ISO_PG_USER:-navidrezadoost}"
ISO_PG_DB="${ISO_PG_DB:-penpot_restore}"
STAMP="${STAMP:-$(date +%Y%m%dT%H%M%S)}"
WORK="${CONSISTENCY_WORK:-$HOME/.local/state/logos-penpot-native/p0-010b2b/consistency/${MODE}-${STAMP}}"

blocked() { echo "BLOCKED: $*" >&2; exit 2; }

blocked_live() {
  case "$1" in
    "$HOME"/.local/share/logos-penpot-native/*) blocked "refusing to touch the live runtime: $1" ;;
  esac
}
case "$SRC" in
  */p0-010b1/iso/objects) : ;;
  *) blocked "refusing to run against a store that is not the isolated ISO store: $SRC" ;;
esac
[ -d "$SRC" ] || blocked "isolated object store not found: $SRC"
blocked_live "$SRC"

mkdir -p "$WORK"

# Drift tests never mutate the real isolated store: they checkpoint a throwaway
# copy so an injected deletion cannot damage the rehearsal data.
PROOF_SRC="$SRC"
if [ "$MODE" != quiesced ]; then
  PROOF_SRC="$WORK/source-copy"
  mkdir -p "$PROOF_SRC"
  cp -a "$SRC/." "$PROOF_SRC/"
fi
hash_dir() { ( cd "$1" && find . -type f -exec sha256sum {} + | sed 's# \./#|#' | LC_ALL=C sort ); }

echo "mode=$MODE"
echo "source=$SRC"
echo "checkpoint_source=$PROOF_SRC"
echo "work=$WORK"

# Simulate a concurrent GC deletion or an object write during the copy window.
simulate_drift() {
  case "$MODE" in
    drift-delete)
      victim="$(find "$PROOF_SRC" -type f -print -quit)"
      [ -n "$victim" ] || blocked "no object files to delete"
      echo "  injecting deletion of an object during the copy window"
      python3 -c 'import os,sys; os.remove(sys.argv[1])' "$victim"
      ;;
    drift-add)
      victim="$PROOF_SRC/proof-drift-object"
      hex="$(printf '%s' "$victim" | sha256sum | cut -c1-8)"
      d="$PROOF_SRC/${hex:0:2}/${hex:2:2}"
      mkdir -p "$d"
      echo "  injecting a new object during the copy window"
      printf 'drift-object\n' > "$d/$(printf '%s' "$victim" | sha256sum | cut -c1-60)"
      ;;
  esac
}

hash_dir "$PROOF_SRC" > "$WORK/live-before.sha256"
mkdir -p "$WORK/copy"
if [ "$MODE" = quiesced ]; then
  cp -a "$PROOF_SRC/." "$WORK/copy/"
else
  # Copy first, then corrupt the source so the before/after check must fire.
  cp -a "$PROOF_SRC/." "$WORK/copy/"
  simulate_drift
fi
hash_dir "$WORK/copy" > "$WORK/copy.sha256"
hash_dir "$PROOF_SRC" > "$WORK/live-after.sha256"

rc=0
if ! cmp -s "$WORK/live-before.sha256" "$WORK/copy.sha256"; then
  echo "FAIL: the copied store differs from the store contents at snapshot start"
  rc=1
fi
if ! cmp -s "$WORK/live-before.sha256" "$WORK/live-after.sha256"; then
  echo "FAIL: the store changed during the copy window (quiescence required)"
  rc=1
fi
if [ "$rc" = 1 ]; then
  echo "RESULT: FAIL CLOSED - checkpoint refused, no consistent package produced"
  exit 1
fi

echo "copy verified against the snapshot-start hash"

ids="$(psql -A -t "host=127.0.0.1 port=$ISO_PG_PORT dbname=$ISO_PG_DB user=$ISO_PG_USER" \
  -v ON_ERROR_STOP=1 -c 'select id from storage_object order by id')"
total=0; missing=0
while read -r id; do
  [ -z "$id" ] && continue
  total=$((total+1))
  hex="${id//-/}"
  [ -f "$WORK/copy/${hex:0:2}/${hex:2:2}/${hex:4}" ] || { echo "missing object: $id"; missing=$((missing+1)); }
done <<< "$ids"
echo "storage_object ids resolved: $((total-missing))/$total"
[ "$missing" = 0 ] || { echo "RESULT: FAIL - $missing database references have no payload"; exit 1; }
echo "RESULT: CONSISTENT - snapshot and object store agree, protocol holds"
