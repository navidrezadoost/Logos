# Authentication simplification discovery

This is an analysis only. Existing account, session and permission behavior
was not changed.

The login UI validates `email` and `password` in
`frontend/src/app/main/ui/auth/login.cljs`. The registration UI validates
email, password, full name and required policy consent in
`frontend/src/app/main/ui/auth/register.cljs`. Backend RPCs in
`backend/src/app/rpc/commands/auth.clj` prepare a signed registration token,
check registration restrictions and duplicate email, create an inactive
profile when verification is required, and send the verification message.
Password checking, lockout and session creation remain in the existing
`backend/src/app/auth/` and auth command flow. The local SMTP configuration is
unset, so a new user cannot receive the normal verification email in this
native setup; the earlier test account used a development-only activation
step. That is not a production onboarding path.

Safe near-term options are to configure a local mail sink for development or
provide a deliberate, explicitly gated local-admin activation workflow that
does not bypass password checks, account state or authorization. Do not disable
authorization or use a universal password.

Username login is a product/schema design change. If selected, add a normalized
unique username alias that maps to one profile, while retaining email for
verification, recovery and notices. Specify normalization, case handling,
rename rules, uniqueness conflicts, account enumeration behavior, migration of
existing profiles, recovery and privacy. Route username and email through the
same password verifier, lockout/rate limit, session creation, audit and
permission checks. Preserve email-based integrations and legacy login during
migration. Require tests for duplicate/case-folded names, wrong passwords,
locked profiles, inactive profiles, recovery, session renewal/logout and
authorized team/project/file access.

No identity change is implemented in P0-007. P0-008/P0-009 remain gated on CTO
review of these choices.
