# ADR-01: Effective Project Authorization

**Status:** Proposed technical decision for Issue #149
**Baseline:** `6d056c97e3c39a9e4f9f1baa6f38f8781b642c8b`
**Product authority:** `LOGOS_PRODUCT_DECISIONS_APPROVED.md`

## Context

Penpot's native authorization centers on Team and existing project/file
relations. Logos adds Organizations, Organization-scoped Projects, direct
Project grants, Branch files, and Main protection. The approved product rules
also require explicit Team-to-Project grants, direct-role precedence,
deterministic resolution, full Organization Owner/Admin content visibility,
and prompt revocation.

At this baseline, `backend/src/app/rpc/permissions.clj` routes Organization
Projects through `get-organization-project-permissions`, which checks active
feature flags and active Organization status, then reads only
`project_profile_rel`. It deliberately does not fall back to Org membership or
legacy Team membership. This is safe isolation for current direct grants, but
it does not implement the approved Team-grant or administrative visibility
rules. Native standalone Project access continues through Penpot's existing
permission helper.

## Decision

Adopt one server-side, resource-aware effective authorization resolver for
Project, File, Branch, snapshot, review, handoff, merge, and activity reads.
Keep native Penpot checks for standalone scopes. For Organization Projects,
resolve access in this order:

1. Reject inactive profile, inactive Organization, deleted resource, disabled
   feature, or revoked/expired membership.
2. Grant Organization Owner/Admin governance visibility for Projects in that
   Organization. This is a distinct `organization-admin-read` authority; it
   MUST NOT imply design edit, Branch contribution, review, handoff, merge, or
   Main-edit authority.
3. Resolve an active direct Project grant. A direct grant takes precedence
   over all Team-derived roles, including a lower direct role; it is not an
   additive capability union.
4. If there is no direct grant, collect active Project grants from Teams for
   which the user is an active member and whose Organization scope matches.
   Resolve multiple grants using an explicit, versioned fixed-role precedence
   table. No custom capability union is allowed.
5. Apply resource-specific constraints and return both effective authority
   and grant provenance for authorized administration/audit.

Every protected route MUST call the same resolver or a documented adapter
that preserves its semantics. This includes editor load/save, Branch RPCs,
review/handoff/merge RPCs, thumbnails, previews, fonts/assets, exports,
links, websocket subscriptions, history, and Activity Board reads. Revocation
must be serialized against in-flight writes using the existing Project lock
boundary where relevant, and session/cache state must not preserve access.

## Alternatives

| Alternative | Reason not selected |
|---|---|
| Keep direct grants only | Conflicts with approved Team-to-Project grant behavior. |
| Union all Team capabilities | Can create undeclared roles and makes access depend on unrelated grant composition. |
| Let Org Owner/Admin inherit Project Owner | Conflates governance visibility with edit, review, and merge powers. |
| Use frontend hiding as the policy | Does not protect direct RPC, export, WebSocket, or asset routes. |

## Trade-offs and compatibility

- A centralized resolver reduces route drift but requires an inventory of all
  existing authorization call sites and may add joins to hot file paths.
- Separate admin-read authority preserves the approved full visibility while
  limiting accidental edit elevation.
- Explicit Team grant rows and role precedence require additive schema and
  admin UI; existing direct grants remain valid during migration.
- Native standalone permissions remain unchanged. Organization Project routes
  must fail closed until all content paths use the resolver.
- Keep Logos flags off by default until route coverage and revocation behavior
  pass negative and concurrency tests.

## Migration and rollout

1. Inventory and classify every Project/File read/write route and its current
   permission helper.
2. Add an additive Project-Team grant relation, with Organization scope and
   role constraints; do not reinterpret legacy `team_id` membership as an
   access grant.
3. Add resolver and compatibility adapters; backfill no implicit grants.
4. Add route-level denial tests for direct API, WS, preview, thumbnail, export,
   font/library assets, and historical data.
5. Add serialization tests proving that revoked grants cannot race a write or
   merge; use Project row lock order already established in the merge flow.
6. Enable feature flags only after staged restore and route-coverage evidence.

Rollback disables the Logos Organization Project flag and leaves additive
grant rows inert. Do not remove or rewrite legacy Team/Project relations in
the first migration.

## Unresolved technical risks

- Exact fixed-role precedence among multiple Team grants must be specified in
  code and mirrored in UI. Product requires determinism but does not list every
  role ordering.
- Nitrate organization-owner read fallback is a separate legacy path; ensure
  it neither overrides nor leaks into Logos Project semantics.
- Cache invalidation and WebSocket revocation latency need runtime evidence.
- The exact route inventory and current negative coverage must be regenerated
  at implementation time.

## Proposed validation

Security-negative matrix across all resource routes; property tests for role
resolution; concurrent revoke-vs-edit and revoke-vs-merge tests; Project scope
cross-organization tests; and restore/rollback validation. These checks were
not run during Issue #149 discovery.
