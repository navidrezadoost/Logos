# LOGOS R34 — Fixed Role Resolution Decision Matrix

**Status:** Technical decision request; Product Owner approval required for
Team-derived role precedence.

The approved product contract requires one deterministic effective role for
multiple active Team grants, prohibits capability union, and gives a direct
Project role precedence. It does not approve a particular Team role order.

## Current implementation

`backend/src/app/rpc/logos_project_roles.clj` uses this fixed order for active
Team grants:

1. `HEAD_OF_DESIGN`
2. `UX_UI_DESIGNER`
3. `DEVELOPER`
4. `UX_RESEARCHER`
5. `PROJECT_VIEWER`

`PROJECT_OWNER` is direct-person only. Direct grants win over Team grants.
Equal-role Team grants use stable Team ID ordering. Revoked, inactive, missing,
malformed and unsupported roles are ignored. Capabilities are selected from one
role and are never unioned.

## Consequence example

If one active Team grants `UX_UI_DESIGNER` and another grants
`HEAD_OF_DESIGN`, the current resolver selects `HEAD_OF_DESIGN`. The effective
role has read capability and no edit capability. This may remove editing that
the UX/UI grant would otherwise provide.

## Options for Product Owner decision

| Option | Result | Benefit | Risk |
| --- | --- | --- | --- |
| Keep current fixed priority | Higher listed role wins | Deterministic and migration-free | A higher role can remove lower-role capabilities |
| Approve a new fixed priority | New order wins everywhere | Predictable after explicit approval | Requires regression and migration review |
| Select one primary Team | An explicit Team supplies the role | Avoids hidden precedence | Needs data, UI and revocation rules |

No option is selected by R34. Team-derived runtime remains disabled. The
resolver change in R34 only normalizes role values and rejects malformed role
codes without changing precedence.
