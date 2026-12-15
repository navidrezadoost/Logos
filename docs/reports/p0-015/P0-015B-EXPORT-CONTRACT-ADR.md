# ADR — Binfile `:include-libraries` export contract

Status: Accepted (P0-015B).
Context: P0-015A dropped unreadable linked libraries and shipped a reduced
archive. P0-015B proved the reduced archive is inconsistent (dangling
per-shape component references after import).

## Decision

Use **atomic denial** for `:include-libraries` exports. The export either
writes every linked library the caller may read or refuses the whole export.

## Alternatives considered

- **Contract B — silent exclusion.** Drop unreadable libraries and ship the
  rest. Rejected: the serialized root keeps per-shape `:component-file`
  references to the dropped library, and import's `lookup-index` keeps unknown
  ids unchanged, producing a dangling reference. Making B safe needs import to
  strip dangling references, a broad change out of scope.
- **Detach on drop.** On denial, fall back to `detach-external-references` so
  the archive loses the references. Rejected as the default: it silently
  changes the user's content (components become plain shapes) with no signal.
  Atomic denial tells the user their access is incomplete.

## Consequences

- A user exporting a file that links a library they cannot read gets a clean
  `:not-found` denial, not a broken archive. They must gain read access to the
  linked library or detach it first.
- Trusted internal/admin callers (`:bfc/trusted-export?`) and fully authorized
  users are unaffected.
- A user-reachable export with no predicate fails closed
  (`:unauthorized-export`); absence of a predicate is never trust.
