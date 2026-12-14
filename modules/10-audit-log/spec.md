# Module 10 — Audit Log

**Build order:** early — write the `AuditService` right after Module 01 (everything uses it); the viewer screen can come in Phase 2 · **Depends on:** 01 · **Used by:** all · **MVP:** recording yes, viewer basic

## 1. Purpose

A permanent, trustworthy record of **who did what, when** — check-in, alert sent, acknowledged, extended, terminated, exited, plus logins, setting changes and exports. It answers disputes ("the guard says the interviewer never acknowledged") and powers each interview's timeline.

## 2. Scope

**In:** recording, append-only protection, query/filter UI, per-interview timeline, export, retention.
**Out:** SIEM integration (later), full application logging (that's separate technical logs).

## 3. User stories

**Admin / HR**
- Search the audit log by date, person, action, interview.
- Open an interview and see its complete ordered timeline.
- Be sure nobody (not even an admin) can edit or delete entries.

**Interviewer / Guard**
- See the timeline of an interview they are involved in (read-only, limited: Guard only while it is active; Interviewer own).

## 4. What gets recorded (action catalogue)

| Area | Actions |
|------|---------|
| Auth | `LOGIN_SUCCESS`, `LOGIN_FAILED`, `ACCOUNT_LOCKED`, `LOGOUT`, `PASSWORD_CHANGED`, `PASSWORD_RESET_REQUESTED`, `PASSWORD_RESET_DONE` |
| Users | `USER_CREATED`, `USER_UPDATED`, `USER_ROLE_CHANGED`, `USER_DEACTIVATED`, `USER_ACTIVATED`, `USER_UNLOCKED`, `INVITE_SENT` |
| Config | `SETTING_CHANGED` (old → new), `ROOM_CREATED`, `ROOM_UPDATED`, `ROOM_DEACTIVATED` |
| Interview | `CHECKED_IN`, `ROOM_CONFLICT_CONFIRMED`, `STARTED` (manual/auto), `OVERTIME_STARTED`, `EXTENDED` (n/max, new deadline), `TERMINATED`, `EXITED`, `EXIT_BACKDATED`, `AUTO_CLOSED`, `ADMIN_FORCED_EXIT`, `LEFT_FLAG_SET` |
| Alerts | `ALERT_OPENED`, `REMINDER_SENT` (n), `ESCALATED`, `ALERT_EXHAUSTED`, `ACKNOWLEDGED` (method EMAIL_LINK / DASHBOARD / ADMIN_ON_BEHALF) |
| Email | `EMAIL_QUEUED`, `EMAIL_SENT`, `EMAIL_FAILED`, `EMAIL_RESENT` (per-attempt detail lives in `email_attempts`) |
| Privacy | `ID_NUMBER_VIEWED`, `EXPORT_CREATED`, `DATA_PURGED` (counts), `CANDIDATE_ERASED` |
| System | `TIMER_RECONCILED` (when reconcile had to rescue something), `RETENTION_RUN` |

## 5. Functional requirements

| ID | Requirement |
|----|-------------|
| FR-AD-1 | Each entry has: `occurred_at` (server UTC), **actor** (user id + role + name snapshot, or `SYSTEM`, or `INTERVIEWER_TOKEN` for email-link acknowledgements), `action`, entity type + id, `interview_id` (if any), `details` JSON (small, no PII beyond what's needed), `ip`, `user_agent`, `request_id`. |
| FR-AD-2 | **Written in the same DB transaction** as the change it describes: no change without an entry, no entry for a rolled-back change. |
| FR-AD-3 | **Append-only:** the application's DB role has `INSERT` and `SELECT` only; a trigger rejects `UPDATE`/`DELETE`. Only the retention job's separate, restricted role can delete rows older than `audit_retention_days`. There is no API to edit or delete. |
| FR-AD-4 | Failed/denied actions that matter (login failed, forbidden attempts to extend) are also logged. |
| FR-AD-5 | Interview timeline = audit rows for that `interview_id` ordered by time, shown with plain-language sentences ("14:02 — Alert emailed to P. Mehta", "14:03 — Acknowledged by P. Mehta via email link"). |
| FR-AD-6 | Filter by date range, actor, action(s), interview ref; paged; CSV export (audited). |
| FR-AD-7 | Details never contain passwords, tokens, ID numbers, photo content, or full email bodies. Candidate identified by interview ref/id, not by name/phone. |
| FR-AD-8 | Phase 3: **tamper-evidence** — each row stores `prev_hash` and `row_hash` (SHA-256 chain); a nightly job verifies the chain and alerts on a break. |

## 6. Data

`audit_log`: id (bigserial), occurred_at, actor_type (`USER`/`SYSTEM`/`TOKEN`), actor_user_id?, actor_role?, actor_label, action, entity_type, entity_id, interview_id?, details (jsonb), ip, user_agent, request_id; (Phase 3) prev_hash, row_hash.
Indexes: `(occurred_at)`, `(interview_id, occurred_at)`, `(actor_user_id, occurred_at)`, `(action, occurred_at)`. Monthly range partitioning optional once volume grows (≈ 20 rows per interview → ~4k/day, small).

## 7. API

| Method | Path | Role | Purpose |
|--------|------|------|---------|
| GET | `/api/admin/audit` | ADMIN | Search (`from,to,actorId,action,interviewId,page,size`) |
| GET | `/api/admin/audit/export` | ADMIN | CSV of the current filter (audited) |
| GET | `/api/interviews/{id}/timeline` | ADMIN, INTERVIEWER (own), GUARD (active) | Human-readable timeline (Module 04) |

## 8. Low-level design (Java)

```
audit/
  AuditService                 // record(AuditEvent) — MANDATORY transaction (Propagation.MANDATORY) so it can't be called outside one
  AuditEvent (record), AuditAction (enum), ActorRef (user | system | token)
  AuditContext                 // request id, ip, user-agent from a servlet filter (MDC)
  AuditLogEntry (entity, no setters), AuditLogRepository (insert + read only)
  TimelineService              // maps entries → sentences (message templates per action)
  AuditController
  AuditRetentionJob            // deletes expired rows using the restricted role; records RETENTION_RUN
```

DB migration: `REVOKE UPDATE, DELETE ON audit_log FROM app_user;` + `BEFORE UPDATE OR DELETE` trigger raising an exception (unless the retention role).

## 9. Edge cases

| Case | Behaviour |
|------|-----------|
| Audit insert fails | The whole transaction fails (we prefer "no action" over "unlogged action") |
| System actions (timer) | Actor `SYSTEM`, label "Timer" |
| Email-link acknowledgement | Actor `TOKEN`, label "Interviewer P. Mehta (email link)" + IP |
| User later renamed/deactivated | Name snapshot in the entry keeps history readable |
| Candidate purged | Entries stay (they hold no PII); timeline shows "Candidate purged" |
| Clock/ordering ties | Order by `(occurred_at, id)` |
| Huge volume later | Partition by month, drop partitions at retention |

## 10. Security & privacy

Admin read-only access; the audit viewer itself is logged for exports. Treat IP/user-agent as personal data of staff → covered by retention. Database role separation is the real protection; mention in the ops runbook.

## 11. Acceptance criteria

1. Every status transition and every email event produces an entry with correct actor and time.
2. Attempting `UPDATE`/`DELETE` as the app role fails at the database.
3. Rolling back an action leaves no audit entry; committing always leaves exactly one.
4. Timeline of a full 2-extension interview reads in correct order and plain language.
5. Admin can filter by actor + date and export.

## 12. Tests

Unit: message templates, `AuditService` requires transaction. Integration: permission test on DB role, rollback atomicity, filter queries, timeline ordering for a scripted full interview.

## 13. Effort

Backend ~3 d · Frontend (audit table, filters, timeline component) ~3 d · Tests ~1.5 d → **≈ 7.5 person-days** (recording core ~2 d is needed in Phase 0/1).
