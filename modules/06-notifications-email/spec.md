# Module 06 — Email Notifications (Outbox, Retry, Log)

**Build order:** 6 (build the outbox early; Module 01 invites and Module 05 need it) · **Depends on:** 02, 10 · **Used by:** 01, 05 · **MVP:** yes

## 1. Purpose

Send every system email **reliably** (never lost, retried if the mail server is down), **once** (no duplicates), and keep a **log of every email and every send attempt**.

## 2. Scope

**In:** email templates, transactional outbox, sender worker with retry/backoff, provider abstraction (SMTP first, SES later), delivery log, Admin email-log screen and manual resend, failure signalling.
**Out:** SMS/WhatsApp/Slack (kept possible by the interface), marketing mail, inbound mail.

## 3. User stories

**Interviewer**
- As an interviewer, I get clear emails: what happened, which candidate/room, how long over, and a button.

**Security Guard**
- As a guard, I'm told if the email to the interviewer failed so I can phone them.

**Admin / HR**
- As an admin, I can see every email sent (to whom, when, which interview, result) and resend a failed one.
- As an admin, I'm warned on my dashboard when emails are failing.

## 4. Email catalogue

| Type | To | When | Key content |
|------|----|------|-------------|
| `OVERTIME_ALERT` | assigned interviewer | Alert opened | Candidate, position, room, allotted time, "over by" time, **Acknowledge** button |
| `OVERTIME_REMINDER` | interviewer | Each unanswered minute | Same + "Reminder n of 5" |
| `ESCALATION` | Admin/HR (`escalation_emails`), CC interviewer | At the 3rd reminder | "Interviewer has not responded for N min" + Acknowledge-on-behalf link (requires login) |
| `ALERT_EXHAUSTED` | Admin/HR | Reminders used up | "No response — please act" |
| `TERMINATED_NOTICE` | interviewer | Final deadline passed | "The interview time is over. The candidate must leave now." |
| `TERMINATED_ADMIN_FYI` | Admin/HR | Same moment (setting) | Same facts, informational |
| `USER_INVITE` | new user | User created / resend | Set-password link (24 h) |
| `PASSWORD_RESET` | user | Forgot password | Reset link (1 h) |

Subjects are specific: `[Action needed] Interview over time — Asha Verma, Room 3B`. Reminders add `Reminder 2/5 —`. Plain-text + HTML versions; large tap-friendly button; the plain link is also printed below the button.

## 5. Functional requirements

| ID | Requirement |
|----|-------------|
| FR-EM-1 | Business code **never** talks to SMTP directly. It calls `OutboxService.enqueue(...)` **inside the same DB transaction** as the state change. If the transaction rolls back, no email exists; if it commits, the email is guaranteed to be queued (the *transactional outbox* pattern). |
| FR-EM-2 | Every email has a unique **idempotency key** (e.g. `alert:{id}:reminder:3`). Enqueueing the same key twice is a no-op. |
| FR-EM-3 | A worker picks `PENDING` rows with `next_attempt_at ≤ now` using `FOR UPDATE SKIP LOCKED`, marks `SENDING` with a lease, sends, and records the result. Polls every **2 s**; also woken right after commit for low latency. |
| FR-EM-4 | **Retry:** on temporary errors (timeouts, 4xx, connection refused) retry with back-off. Time-critical types (`OVERTIME_*`, `ESCALATION`, `TERMINATED_*`): delays **5 s, 15 s, 30 s, 60 s, 120 s** (max 6 attempts). Others: **1, 5, 15, 60, 240 min** (max 6). Permanent errors (invalid address, 5xx "user unknown") → `FAILED` immediately. |
| FR-EM-5 | A **stuck `SENDING`** row (worker crashed) is released after a 2-minute lease and retried. A rare duplicate is possible in that crash window — accepted and documented (at-least-once delivery). |
| FR-EM-6 | **Log everything:** `email_outbox` keeps the message and final status; `email_attempts` keeps one row per attempt (time, result, provider response/message-id, error text). Bodies are kept for the retention period only (they contain candidate names). |
| FR-EM-7 | When a time-critical email becomes `FAILED`: audit `EMAIL_FAILED`, SSE `email.failed` (Guard/Admin banner), and — for alert emails — a fallback copy to Admin/HR. |
| FR-EM-8 | Admin can **resend** a failed/any email (creates a new outbox row linked to the original; audited). |
| FR-EM-9 | Sender is an interface: `SmtpEmailSender` (JavaMailSender, TLS) now; `SesEmailSender` / `SendGridEmailSender` later; `LoggingEmailSender` for dev/tests; Mailpit/GreenMail in dev. |
| FR-EM-10 | Templates are Thymeleaf files with HTML auto-escaping; variables are limited to what the email needs. |
| FR-EM-11 | Deliverability setup is part of go-live: dedicated sender (e.g. `alerts@company.com`), **SPF, DKIM, DMARC** configured, allow-listed by the company mail system so alerts don't land in spam. |

## 6. Why retry alone is not enough

The alert cycle is time-based and **does not wait for email success**: reminders continue every minute even if email #1 is stuck. When SMTP recovers, the outbox sends what is queued — the interviewer may then get several emails at once. To avoid a confusing flood, when the worker is about to send an `OVERTIME_REMINDER` and a *newer* reminder for the same alert is already queued, it **skips the older one** (marked `SUPERSEDED`) and sends only the newest. Alert (#1) and escalation are never skipped.

## 7. Data

`email_outbox`: id, type, interview_id?, alert_id?, to_address, cc_addresses, subject, body_html, body_text, status (`PENDING`/`SENDING`/`SENT`/`FAILED`/`SUPERSEDED`), attempts, next_attempt_at, lease_until, last_error, provider_message_id, idempotency_key (unique), related_email_id (for resend), created_at, sent_at.
`email_attempts`: id, email_id, attempted_at, outcome (`OK`/`TEMP_FAIL`/`PERM_FAIL`), response_code, response_text, duration_ms.

Indexes: `(status, next_attempt_at)`, `(interview_id)`, unique `idempotency_key`.

## 8. API

| Method | Path | Role | Purpose |
|--------|------|------|---------|
| GET | `/api/admin/emails` | ADMIN | Search the log (date, type, status, to, interview) |
| GET | `/api/admin/emails/{id}` | ADMIN | One email with all attempts |
| POST | `/api/admin/emails/{id}/resend` | ADMIN | Queue a copy |
| GET | `/api/admin/emails/stats` | ADMIN | Counts by status for the dashboard banner |

## 9. Low-level design (Java)

```
notification/
  OutboxService            // enqueue(EmailCommand) : idempotent insert; registers after-commit "wake worker"
  EmailCommand (record)    // type, to, cc, templateModel, interviewId, alertId, idempotencyKey
  EmailTemplateService     // renders subject + html + text (Thymeleaf), builds ack/reset links from base URL setting
  EmailOutbox, EmailAttempt (entities), repositories (claimDue(limit) with SKIP LOCKED)
  OutboxWorker             // @Scheduled(fixedDelay=2s) + wake-up; claim → send → record
  RetryPolicy              // nextDelay(type, attempts), isTemporary(Throwable/response)
  EmailSender (interface)  // SendResult send(OutgoingEmail)
  SmtpEmailSender, LoggingEmailSender, (later) SesEmailSender
  EmailAdminController
  EmailFailureListener     // on FAILED: audit + SSE + fallback to admins
```

The worker loop is deliberately small and fully testable: `claim → render? (already stored) → send → mark`. Rendering happens at **enqueue** time so a resend sends exactly what was originally composed.

## 10. Edge cases

| Case | Behaviour |
|------|-----------|
| SMTP down for 10 min | Rows stay `PENDING` with growing delays (capped); reminders are superseded; on recovery newest reminder is sent |
| App crashes after SMTP accepted but before marking `SENT` | Possible duplicate after lease expiry; harmless (same content, same link) |
| Interviewer's mailbox full / bounce later | Async bounce arrives after `SENT`; handled in Phase 3 via provider webhook; MVP relies on Admin seeing the guard's phone follow-up |
| Interviewer email missing/invalid | Blocked at user creation (validation); if it still fails → FAILED + fallback |
| Duplicate enqueue from a retrying handler | Unique idempotency key → ignored |
| Template error (bad variable) | Fails at enqueue time → rolls back the transaction → visible in tests, never silent in production because templates are covered by tests |
| Huge backlog | Worker batch size 20, parallelism 2; metrics on queue depth |
| Time-zone in email text | Rendered in `company_timezone` |

## 11. Security & privacy notes

- Emails contain candidate **name, position, room** only — never phone, email, ID number, photo.
- Ack link token is the only secret in the mail; never log it. Log lines show the email id, not the body.
- Dev/test environments must use a catch-all (Mailpit) so test mails never reach real people.
- Bodies purged with the retention job (Module 11).

## 12. Acceptance criteria

1. Killing the SMTP server during a cycle loses no email; all arrive after it returns (older reminders superseded).
2. The same idempotency key never produces two rows.
3. A rolled-back transaction leaves no outbox row.
4. Each email shows ≥ 1 attempt row; failed ones show the error.
5. Admin can find "all emails for interview X" and resend one.
6. Dev environment cannot send to external addresses.

## 13. Tests

Unit: RetryPolicy table, supersede logic, template rendering (golden files). Integration: GreenMail SMTP with scripted failures (timeout, 4xx, 5xx), worker crash during `SENDING`, concurrent workers (`SKIP LOCKED`), transaction rollback semantics. Manual: real SMTP relay, check spam score/DKIM.

## 14. Effort

Backend ~6 d · Frontend (email log table, resend, banner) ~1.5 d · Templates + deliverability setup ~1.5 d · Tests ~2 d → **≈ 11 person-days**.
