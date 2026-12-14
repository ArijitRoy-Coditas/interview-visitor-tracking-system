# Module 01 — Authentication, Roles and User Management

**Build order:** 1 · **Depends on:** nothing · **Used by:** every other module · **MVP:** yes (user-management UI can be basic)

## 1. Purpose

Make sure only known people can log in, and that each person only reaches the screens and data allowed for their role. Admin/HR creates and manages the Guards, Interviewers and other Admins.

## 2. Scope

**In:** login/logout, sessions, password rules, lockout, forgot/reset password, role-based access control (RBAC), user CRUD (activate/deactivate), first-login password change.
**Out (later):** SSO (Google Workspace / Azure AD), 2-factor auth, self-registration.

## 3. User stories

**Security Guard**
- As a guard, I log in with email and password so I can open the gate dashboard.
- As a guard on a shared desk tablet, I stay logged in during my shift but am logged out after a long idle time, so a stranger cannot use the screen.

**Interviewer**
- As an interviewer, I log in to see my own candidates and acknowledgements.
- As an interviewer, I can reset a forgotten password by email.

**Admin / HR**
- As an admin, I create a user (name, email, role) and the user gets an invite email to set a password.
- As an admin, I deactivate a user who left; they are logged out immediately and cannot log in, but their history stays.
- As an admin, I unlock an account that was locked after failed attempts.
- As an admin, I change a user's role.

## 4. Functional requirements

| ID | Requirement |
|----|-------------|
| FR-AU-1 | Login with email + password. Generic error ("Email or password is wrong") so attackers cannot tell which was wrong. |
| FR-AU-2 | Passwords hashed with **Argon2id** (or BCrypt cost ≥ 12). Minimum 10 characters, checked against a short list of common passwords. |
| FR-AU-3 | After **5** failed attempts → account locked for **15 min** (or until Admin unlocks). Every attempt is audited. |
| FR-AU-4 | New/reset users get a **one-time token link** (expires in 24 h) to set a password. Admin never sees or sets a user's password. |
| FR-AU-5 | Session: HttpOnly + Secure + SameSite=Lax cookie. Idle timeout default **60 min** (`session_idle_minutes`), absolute timeout **12 h**. Only real user requests count as activity — an open SSE stream or its heartbeat does not (see Module 07). |
| FR-AU-6 | CSRF protection on all state-changing requests (double-submit token). |
| FR-AU-7 | One role per user: `GUARD`, `INTERVIEWER`, `ADMIN`. Server checks the role on **every** endpoint (`@PreAuthorize`) and filters data by owner (an interviewer only gets their own interviews). |
| FR-AU-8 | Deactivating a user invalidates all of their sessions at once and removes them from the "assignable interviewer" list. |
| FR-AU-9 | The last active Admin cannot be deactivated or demoted. |
| FR-AU-10 | Email must be unique (case-insensitive). |
| FR-AU-11 | Login, logout, lockout, password change/reset and every user-management action are written to the audit log (Module 10). |
| FR-AU-12 | Forgot-password always responds "If that email exists, we sent a link" (no user enumeration). |

## 5. Business rules

- Roles are fixed in code (an enum), not editable at runtime — keeps access rules simple to reason about.
- An interviewer who is deactivated while candidates are still assigned to them: open interviews continue; alerts for them go to Admin as well (see Module 05 edge cases).
- Users are **never hard-deleted** (history needs them). "Delete" = deactivate; personal data can be anonymised on request (Module 11).

## 6. Data

Full definitions in [../../docs/database-schema.md](../../docs/database-schema.md).

`users`: id, name, email (unique, lower-case), phone, role, password_hash, active, must_change_password, failed_attempts, locked_until, last_login_at, created_at, updated_at, created_by.
`user_tokens`: id, user_id, type (`INVITE` | `PASSWORD_RESET`), token_hash, expires_at, used_at, created_at.
Session storage: Spring Session JDBC tables.

## 7. API

| Method | Path | Role | Purpose |
|--------|------|------|---------|
| POST | `/api/auth/login` | public | Email + password → session cookie |
| POST | `/api/auth/logout` | any logged-in | End session |
| GET | `/api/auth/me` | any logged-in | Current user + role (used by the SPA to pick the dashboard) |
| POST | `/api/auth/change-password` | any logged-in | Change own password (old + new) |
| POST | `/api/auth/forgot-password` | public | Send reset email |
| POST | `/api/auth/reset-password` | public (token) | Set password using token |
| GET | `/api/admin/users` | ADMIN | List/filter users (role, active, search) |
| POST | `/api/admin/users` | ADMIN | Create user + send invite |
| GET | `/api/admin/users/{id}` | ADMIN | User details |
| PATCH | `/api/admin/users/{id}` | ADMIN | Edit name, phone, role |
| POST | `/api/admin/users/{id}/deactivate` | ADMIN | Deactivate (kills sessions) |
| POST | `/api/admin/users/{id}/activate` | ADMIN | Re-activate |
| POST | `/api/admin/users/{id}/unlock` | ADMIN | Clear lockout |
| POST | `/api/admin/users/{id}/resend-invite` | ADMIN | New invite/reset link |
| GET | `/api/lookups/interviewers` | GUARD, ADMIN | Active interviewers (id + name only) for the check-in dropdown |

## 8. Low-level design (Java)

```
auth/
  SecurityConfig            // filter chain, CSRF, session, URL rules, CORS (same-origin only)
  AuthController            // login/logout/me/change/forgot/reset
  AuthService               // verify credentials, lockout counting, issue tokens
  LoginAttemptService       // failed_attempts / locked_until updates (own transaction)
  AppUserDetailsService     // loads users → UserDetails with ROLE_*
  CurrentUser               // helper: id(), role(), requireOwner(ownerId)
  PasswordPolicy            // length + common-password check
  SessionRegistryService    // expire all sessions of a user (deactivate)
user/
  User (entity), Role (enum), UserRepository
  UserToken (entity), UserTokenRepository
  UserAdminController, UserAdminService
  UserLookupController      // /api/lookups/interviewers
```

Important methods:
- `AuthService.login(email, rawPassword, ip)` → checks `active`, `locked_until`, password; on failure `LoginAttemptService.recordFailure`; on success resets counter, audits.
- `UserAdminService.deactivate(id, actor)` → guards "last admin" rule, sets `active=false`, calls `SessionRegistryService.expireAll(id)`, audits.
- `UserAdminService.create(cmd, actor)` → creates user with random unusable password, creates `INVITE` token (store hash only), queues `USER_INVITE` email via Module 06.

## 9. Edge cases

| Case | Behaviour |
|------|-----------|
| Guard forgets password at shift start | Admin presses "Resend invite" → reset link; guard sets new password |
| User is deactivated mid-session | Next request returns 401; SSE stream closed |
| Two admins edit the same user | Optimistic locking (`version`) → second gets 409 "changed by someone else" |
| Token reused or expired | Clear message, offer "Request a new link" |
| Brute-force from one IP on many accounts | Per-IP rate limit (e.g. 20 attempts / 10 min) in addition to per-account lockout |
| Email in different case | Normalised to lower case before lookup/unique check |
| Admin demotes self | Allowed only if another active Admin exists |

## 10. Security notes

- Never log passwords or tokens. Store only token **hashes**.
- Generic login errors; constant-time comparisons for tokens.
- Security headers: HSTS, `X-Content-Type-Options`, `frame-ancestors 'none'`, CSP.
- Camera permission policy: allow `camera=(self)` only.

## 11. Acceptance criteria

1. A guard cannot call `/api/admin/*` (403) even with a hand-crafted request.
2. An interviewer requesting another interviewer's interview gets 404/403.
3. 5 wrong passwords lock the account; the 6th attempt with the right password still fails until the lock expires or Admin unlocks.
4. Deactivating a user ends their open session within one request.
5. Invite token works once and only before expiry.
6. All auth events appear in the audit log.

## 12. Tests

Unit: PasswordPolicy, lockout maths with fake `Clock`. Integration (Testcontainers): login/lockout flow, RBAC matrix test that hits **every** endpoint with every role and asserts the expected 2xx/403 (generated from the API table). Security: session fixation, CSRF missing → 403.

## 13. Effort

Backend ~4 d · Frontend (login, change password, user admin screens) ~3 d · Tests ~1 d → **≈ 8 person-days**.
