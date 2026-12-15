# Username and password authentication contract

## Status: not designed or implemented

The upstream login form and `login-with-password` RPC use an email and
password. The backend already has password verification, account lockout,
session creation, logout, and permission checks. This recovery made no auth
changes and does not claim username login.

The requested username requires a deliberate identity design. A username
alias must map to one profile without bypassing upstream credential checks,
lockout, session, or permission behavior. The design must address uniqueness,
normalization, migration, recovery, privacy, and the relationship to Penpot's
email identity before any schema or UI change.

No default account, shared password, credential, or plaintext password was
created or recorded. Finalizing this contract is deferred until R0 runs and
the upstream auth path is qualified in the native app.
