# Step 2: password change, admin reset, two-factor sign-in

Requirements SEC-PW, SEC-RESET, SEC-2FA in [../technical-requirements.md](../technical-requirements.md).

## Decisions
- Reset is by an administrator (no mail server): a one-time temporary password, shown once.
- A temporary password, or required two-factor setup, gives a token with **no permissions** until it is done. The server
  enforces this; the web app only follows.
- Two-factor is TOTP (RFC 6238: SHA-1, 6 digits, 30 s, one step of clock drift), secret encrypted with `FieldCrypto`,
  each code usable once, 10 single-use recovery codes stored hashed.
- Mandatory two-factor for privileged users is a setting, `REQUIRE_2FA`, off by default so DEMO accounts keep working.
  Turn it on in production.
- No QR code: the secret is typed into the authenticator app (a QR needs a new web dependency).
- An administrator cannot reset themselves, a user with privileged permissions they lack, or a user of another facility.
- An access token already issued stays valid until it expires (10 minutes).

## API
| Endpoint | Who |
|---|---|
| `POST /auth/login` `{username, password, code?}`: 401 `MFA_REQUIRED`, `MFA_INVALID` | public |
| `POST /auth/password` `{currentPassword, newPassword}`: new session, all others end | signed in |
| `POST /auth/2fa/setup` `{password}` → `{secret, otpauthUri}` | signed in |
| `POST /auth/2fa/enable` `{code}` → `{recoveryCodes}`; other sessions end | signed in |
| `POST /auth/2fa/disable` `{password, code}` (refused where mandatory) | signed in |
| `POST /admin/users/{id}/reset-password` → `{temporaryPassword}` | `user.manage` |
| `POST /admin/users/{id}/reset-2fa` | `user.manage` |
| `GET /auth/me` adds `setupRequired` (`PASSWORD`, `TWO_FACTOR` or null) and `twoFactorEnabled` | signed in |

## Order
Tests, then code for: password change, reset and forced change, two-factor, web screens, docs.
