# Authentication security acceptance report

## Status: not run

No auth code or session behavior changed. No account was created and no
password was used in this recovery. The following acceptance cases remain
unrun:

- Valid username/password login.
- Wrong password and unknown username errors.
- Session restoration after refresh.
- Logout and session invalidation.
- Unauthenticated API denial.
- Cross-user file access denial.
- Confirmation that password material does not enter logs or repository
  files.

The upstream password RPC currently accepts email identity. Username support
must preserve its password hash verification, lockout, session cookie, and
permission checks. Do not expose a local setup account outside loopback or
store plaintext passwords.
