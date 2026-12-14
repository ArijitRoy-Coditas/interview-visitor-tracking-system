# Module 05 — Timers, Overtime Alerts and Acknowledgement

**Build order:** 5 · **Depends on:** 02, 04, 06, 10 · **Used by:** 04, 07, 08 · **MVP:** yes (the heart of the product)

## 1. Purpose

Make sure that **on the server, on time, without any browser open**:
1. the interview deadline is noticed,
2. the interviewer is alerted and re-alerted until they respond,
3. unanswered alerts escalate,
4. the last deadline terminates the interview.

It also handles the **Acknowledge** action (email link, dashboard, or Admin on behalf).

## 2. Scope

**In:** Quartz scheduling, deadline/reminder/auto-start/EOD/reconcile jobs, overtime alert records, reminder + escalation logic, acknowledgement tokens and endpoints, timer health metrics.
**Out:** sending the actual email (Module 06), status rules (Module 04 — this module *calls* it).

## 3. User stories

**Interviewer**
- As an interviewer, when my candidate's time is over I get an email with an **Acknowledge** button, so I can answer from my phone without logging in.
- As an interviewer, if I miss it, I get another email every minute so I don't forget.
- As an interviewer with two candidates overrunning, I can acknowledge both from one page.

**Security Guard**
- As a guard, I see "Waiting for interviewer…", then "Acknowledged — you may extend", and a red alert when the interview is terminated, all live.
- As a guard, I see "Interviewer not responding — contact HR" when reminders are exhausted.

**Admin / HR**
- As an admin, I get an escalation email when an interviewer ignores 3 reminders, and I can acknowledge on their behalf.
- As an admin, I can see a health page: how many timers are pending and whether any are overdue.

## 4. Alert cycle in plain words

For each deadline that passes while the candidate is still inside (and extensions remain), the system opens an **alert** (one per *cycle*: 0 = first deadline, 1 = after 1st extension, …).

| Time after deadline | What happens (defaults) |
|---------------------|-------------------------|
| +0 s | Alert opened. **Email #1** to interviewer (Acknowledge link). Status → OVERTIME |
| +60 s | Not acknowledged → **Reminder 1** |
| +120 s | **Reminder 2** |
| +180 s | **Reminder 3** + **Escalation email to Admin/HR** (interviewer in CC). Guard sees "Interviewer not responding" |
| +240 s | **Reminder 4** |
| +300 s | **Reminder 5** (last) |
| +360 s | Still nothing → alert marked **EXHAUSTED**; final notice to Admin/HR; guard sees "Unacknowledged — contact HR". Reminders stop. |

An exhausted alert can **still be acknowledged** later (by the interviewer or Admin) — the guard can then extend. Silence never terminates the interview by itself and never lets the guard extend.

When the **last** allowed deadline passes, there is **no alert cycle**: status → TERMINATED, one "must leave now" email (plus Admin FYI), persistent guard alert.

All numbers come from [Module 02](../02-settings-and-rooms/spec.md) settings and are **copied onto the alert** when it opens.

## 5. Sequence diagram — alert → acknowledge → extend → terminate

```mermaid
sequenceDiagram
    autonumber
    actor Guard
    participant App as Server (API + lifecycle)
    participant Q as Quartz timers (DB)
    participant Out as Email outbox + SMTP
    actor Int as Interviewer
    actor Adm as Admin/HR

    Guard->>App: Check-in candidate (X = 60 min)
    App->>Q: schedule DeadlineJob(cycle 0) at +60 min
    Note over Q: Timer lives in PostgreSQL.<br/>Survives restarts, runs with no browser open.

    Q-->>App: DeadlineJob fires (cycle 0)
    App->>App: lock interview, status → OVERTIME, open alert #0
    App->>Out: queue "Overtime alert" email (Acknowledge link)
    App->>Q: schedule ReminderJob at +60 s
    Out-->>Int: Email #1
    App-->>Guard: SSE: "Overtime — waiting for interviewer"

    loop every 60 s while NOT acknowledged (max 5)
        Q-->>App: ReminderJob fires
        App->>Out: queue Reminder n
        Out-->>Int: Reminder n
        opt n = 3
            App->>Out: queue Escalation email
            Out-->>Adm: Escalation (interviewer in CC)
            App-->>Guard: SSE: "Interviewer not responding"
        end
    end

    Int->>App: Open link, tap Acknowledge (POST with token)
    App->>App: alert → ACKNOWLEDGED, cancel ReminderJob
    App-->>Guard: SSE: "Acknowledged — you may Extend"

    Guard->>App: Extend (+15 min)
    App->>App: lock, check acknowledged and extensions_used < max,<br/>status → EXTENDED (1/2), deadline = now + 15 min, close alert
    App->>Q: schedule DeadlineJob(cycle 1)

    Note over Q,App: Cycle 1 repeats: deadline → alert → acknowledge → Extend (2/2)

    Q-->>App: DeadlineJob fires (cycle 2) — extensions_used = max
    App->>App: status → TERMINATED, no alert cycle
    App->>Out: queue "Candidate must leave now" email
    Out-->>Int: Terminated notice (Admin gets FYI copy)
    App-->>Guard: SSE: HIGH-PRIORITY red alert

    Guard->>App: Mark Exit
    App->>App: status → EXITED, exited_at = now, cancel all timers
    App-->>Guard: SSE: candidate removed from list
```

## 6. Timer design

### 6.1 Core idea: database is the truth, Quartz is the alarm clock

| What | Truth stored in | Alarm (Quartz) |
|------|-----------------|----------------|
| Interview deadline | `interviews.deadline_at` + `current_cycle_no` | `DeadlineJob` key `deadline:{interviewId}:{cycleNo}` fires at `deadline_at` |
| Next reminder | `overtime_alerts.next_reminder_at`, `reminders_sent` | `ReminderJob` key `reminder:{alertId}` (one-shot, re-scheduled after each send) |
| Auto switch to *In Interview* | `interviews.checked_in_at + auto_start_minutes` | `AutoStartJob` key `autostart:{interviewId}` |
| End-of-day close | `eod_close_time` setting | cron `EodCloseJob` |
| Safety net | the rows above | `ReconcileJob` every 30 s + once at startup |

Job data contains **only ids** (never copied state), so a job always works with the current database state.

### 6.2 Quartz setup

- `spring-boot-starter-quartz`, **JDBC job store** in the app's PostgreSQL (Flyway creates `QRTZ_*` tables).
- `org.quartz.jobStore.isClustered=true`, instance id `AUTO` → safe if a second app instance is added.
- `misfireThreshold = 60 s`; deadline and reminder triggers use **"fire now"** misfire policy (fire once, immediately, never a burst of missed fires).
- Thread pool 10 (more than enough).
- Jobs are thin: parse ids → call a handler bean. All logic lives in handlers, which are unit-testable.

### 6.3 Handlers are idempotent (this is what makes everything safe)

`DeadlineHandler.onDeadline(interviewId, cycleNo)`:
```
tx: lock interview (FOR UPDATE)
    if status is EXITED/TERMINATED            → return (nothing to do)
    if interview.current_cycle_no != cycleNo  → return (stale job; extension already moved on)
    if now < interview.deadline_at - 1s       → reschedule at deadline_at, return (fired early)
    decision = stateMachine.decide(DeadlineReached)
    T3/T5: status → OVERTIME; alertService.open(interview)  (unique (interview_id, cycle_no) → can't open twice)
    T6   : status → TERMINATED; queue TERMINATED email (+ Admin FYI); cancel jobs
after commit: schedule ReminderJob; publish SSE events
```

`ReminderHandler.onReminder(alertId)`:
```
tx: lock alert + interview
    if alert.status != OPEN or interview.status == EXITED  → return (answered or gone)
    if now < alert.next_reminder_at - 1s                   → reschedule, return
    if alert.reminders_sent < max_reminders:
         reminders_sent++ ; queue REMINDER (key alert:{id}:reminder:{n})
         if reminders_sent == escalate_after && escalated_at is null: queue ESCALATION ; escalated_at = now
         next_reminder_at = now + interval
    else:
         exhausted_at = now ; queue EXHAUSTED notice to Admin ; (no more scheduling)
after commit: reschedule ReminderJob (unless exhausted); publish SSE
```

Duplicate protection comes from three layers: row locks, state checks above, and the **unique idempotency key** on every queued email.

### 6.4 Reconcile job (safety net)

Runs at startup (after the app is ready) and every 30 s, cluster-safe (`FOR UPDATE SKIP LOCKED`):

1. Interviews in `CHECKED_IN / IN_INTERVIEW / EXTENDED` with `deadline_at < now − 10 s` → `DeadlineHandler`.
2. Alerts `OPEN` with `next_reminder_at < now − 10 s` → `ReminderHandler`.
3. `CHECKED_IN` interviews past `auto_start_minutes` → auto start.
4. Interviews/alerts that **should** have a Quartz trigger but don't → re-create it.

Result: even if a timer is lost, deleted, or the app was down, work happens within ~40 s of the app being healthy (immediately at startup).

### 6.5 Failure handling

| Failure | What happens | Recovery |
|---------|--------------|----------|
| **Server restarts / crashes mid-timer** | Quartz triggers are in PostgreSQL → still there | On startup, Quartz fires misfired triggers ("fire now"); reconcile runs once immediately. Overdue deadlines are handled right away. |
| **Downtime spans several reminders** | Only **one** catch-up reminder is sent, not a burst (misfire policy + state-based handler) | Schedule continues from `now` |
| **Downtime spans a whole extension** | Handler sees `deadline_at` long gone | Goes straight to the correct state (e.g. TERMINATED); the email says "over time by *N* minutes" computed from `deadline_at` |
| **Job throws an exception** | Transaction rolls back; state unchanged | Quartz re-fires (limited retries); if still failing, reconcile retries every 30 s; error metric + log; alert on repeated failure |
| **Job lost / trigger deleted** | Row still says "due" | Reconcile finds and fires it |
| **Two instances fire the same job** | Quartz cluster prevents it; if it happens, row lock + state check + unique keys make the second a no-op | — |
| **PostgreSQL down** | Nothing can run (also the API is down) | On recovery, reconcile handles everything overdue; health check fails so ops is paged |
| **SMTP/provider down** | Alert cycle continues independently of email delivery. The outbox retries (Module 06). If an alert email is still `FAILED`, Admin gets a dashboard banner and the guard sees "Email to interviewer failed — call them" | Manual phone call; outbox retries/Admin "resend" |
| **Email delivered but never read** | Normal "no acknowledgement" path → reminders → escalation → exhausted | Admin acknowledges on behalf |
| **Clock skew between instances** | All comparisons use the DB-stored UTC instants and one NTP-synced clock; 1 s tolerance in handlers | Monitor NTP |
| **Settings changed mid-alert** | Alert keeps its snapshot | — |
| **Timer fires before the DB commit of the extension is visible** | Handler re-reads under lock; cycle number mismatch → stale job ignored | — |
| **Scheduling fails after a successful commit** (crash between commit and `scheduleDeadline`) | State is correct, alarm missing | Reconcile re-creates/fires it |

### 6.6 Monitoring

- Gauge `timers_overdue_count` (rows past due by > 60 s): alert if > 0 for 2 min.
- Counter `alerts_opened`, `reminders_sent`, `escalations`, `exhausted`, `handler_errors`.
- `GET /api/admin/system/timers` (ADMIN): pending/overdue counts, last reconcile time, Quartz scheduler state.
- Health indicator turns DOWN if reconcile has not run for > 2 min.

## 7. Acknowledgement design

**Link:** `https://<host>/ack/<token>`. The token is 32 random bytes (base64url); only its SHA-256 hash is stored (`overtime_alerts.ack_token_hash`). All emails of one alert (initial + reminders) use the **same** link.

**Why the link opens a page instead of acknowledging on `GET`:** many mail systems *pre-fetch* links to scan them for viruses. If a `GET` acknowledged, a scanner could "acknowledge" before any human read the mail. So: the link shows a small page ("Asha Verma — Room 3B — over time by 4 min") with one big **Acknowledge** button that sends a `POST`. That is still *one tap* for the interviewer. *(If you prefer true one-click-on-open and accept the scanner risk, it is a small change — flagged as an open decision.)*

Flow of `POST /api/public/acks/{token}`:
1. Hash the token, find the alert. Unknown/expired → generic "link not valid".
2. Lock alert + interview. Apply the table:

| Situation | Response shown to interviewer |
|-----------|-------------------------------|
| Alert OPEN | ✅ "Acknowledged. The guard can now extend." Alert → ACKNOWLEDGED (time, IP, user-agent stored), cancel ReminderJob, SSE to guard |
| Already acknowledged | ✅ same message (idempotent) |
| Alert closed because guard extended / newer cycle exists | ℹ️ "This alert is outdated. Open your dashboard for the current one." |
| Interview EXITED | ℹ️ "Candidate has already left. No action needed." |
| Interview TERMINATED | ⚠️ "Time is over. The candidate must leave now." |
| Token expired (alert closed + 24 h) | "Link expired" |

3. If setting `ack_requires_login = true`: user must be logged in **as the assigned interviewer**; otherwise redirect to login and back.
4. **Acknowledge all:** the page lists *all* of this interviewer's open alerts (if >1) with an "Acknowledge all" button; each is acknowledged and audited individually.

Other ways to acknowledge: interviewer dashboard button; **Admin on behalf** (note required, audited with method `ADMIN_ON_BEHALF`).

Public endpoints are rate-limited per IP and never reveal more than candidate name, room and timing.

## 8. Data

`overtime_alerts` (full DDL in [schema](../../docs/database-schema.md)):

| Column | Purpose |
|--------|---------|
| id, interview_id, cycle_no | unique `(interview_id, cycle_no)` |
| status | `OPEN` → `ACKNOWLEDGED` → `CLOSED` |
| opened_at, closed_at, close_reason | `EXTENDED` / `EXITED` / `TERMINATED` |
| reminder_interval_seconds, max_reminders, escalate_after_reminders | settings snapshot |
| reminders_sent, next_reminder_at, escalated_at, exhausted_at | reminder progress |
| ack_token_hash, ack_token_expires_at | link security |
| acknowledged_at, acknowledged_by, ack_method (`EMAIL_LINK`/`DASHBOARD`/`ADMIN_ON_BEHALF`), ack_ip, ack_user_agent | who/how |

Quartz tables `QRTZ_*` are created by migration.

## 9. API

| Method | Path | Role | Purpose |
|--------|------|------|---------|
| GET | `/api/public/acks/{token}` | public (token) | Preview for the acknowledge page |
| POST | `/api/public/acks/{token}` | public (token) | Acknowledge (optionally `{"all": true}`) |
| POST | `/api/interviews/{id}/acknowledge` | INTERVIEWER (own) | Acknowledge from dashboard |
| POST | `/api/admin/alerts/{alertId}/acknowledge` | ADMIN | On behalf; `{note}` required |
| GET | `/api/interviews/{id}/alerts` | ADMIN, INTERVIEWER (own) | Alert history for one interview |
| GET | `/api/admin/system/timers` | ADMIN | Timer health |

## 10. Low-level design (Java)

```
timer/
  QuartzConfig                 // job store, cluster, misfire, JobFactory with Spring injection
  TimerService                 // scheduleDeadline(iv), scheduleReminder(alert), scheduleAutoStart(iv), cancelAll(ivId)
  jobs/ DeadlineJob, ReminderJob, AutoStartJob, EodCloseJob, ReconcileJob   // thin: id → handler
  handler/ DeadlineHandler, ReminderHandler, AutoStartHandler
  TimerEventListener           // @TransactionalEventListener(AFTER_COMMIT): InterviewCheckedIn/Extended → schedule; Exited/Terminated → cancel
  TimerHealthIndicator, TimerMetrics
alert/
  OvertimeAlert (entity), AlertStatus, AckMethod, OvertimeAlertRepository
       // findByIdForUpdate, findOpenDue(now), findByInterviewAndCycle, findOpenByInterviewer(userId)
  AlertService                 // open(iv), currentOpenAlert(iv), acknowledge(alert, actor/method), closeAsExtended/Exited
  AckTokenService              // generate(), hash(token), verify()
  AckPublicController, AckController (dashboard), AlertAdminController
  AlertNotifier                // builds email commands (ALERT, REMINDER, ESCALATION, EXHAUSTED, TERMINATED) → Module 06
```

Collaboration: `DeadlineHandler` → `InterviewStateMachine` (04) → `AlertService.open` → `AlertNotifier` → `OutboxService.enqueue` (06) → after commit `TimerService.scheduleReminder` + `RealtimePublisher` (07).

## 11. Edge cases specific to this module

| Case | Behaviour |
|------|-----------|
| **Interviewer never responds** | Reminders → escalation at #3 → exhausted at +6 min. Admin acknowledges on behalf, or guard exits the candidate. No auto-terminate, no guard extension. |
| **Interviewer has two candidates at once** | Two independent alerts, each with its own emails (subject contains candidate name + room). Acknowledge page offers "Acknowledge all". Escalation counts are per alert. |
| **Interviewer is on leave / deactivated** | Escalation email is also sent at the **initial** alert to Admins when the interviewer is inactive; Admin acknowledges on behalf. |
| **Email address bounces / typo** | Outbox marks FAILED after retries → Admin banner + guard sees "Email to interviewer failed — call them". |
| **Forwarded link** | Anyone with the link can acknowledge (accepted tradeoff for convenience). Mitigation: audit shows IP/UA; optional `ack_requires_login`. |
| **Acknowledge arrives exactly when guard exits** | Lock order: whichever is first; the other sees the new state and responds politely. |
| **Old link from cycle 0 used during cycle 1** | "Outdated alert" page; cannot acknowledge cycle 1 with cycle 0's token. |
| **Acknowledged, but guard never extends** | Interview stays OVERTIME (acknowledged). Guard dashboard keeps it amber with "Acknowledged — extend or exit". EOD auto-close is the final net. |
| **Settings: `max_reminders` lowered while alert open** | No effect (snapshot). |
| **Terminated email fails** | Retried by outbox; guard alert is independent and always shown. |
| **Reminders vs. interviewer's phone on silent** | Out of scope for MVP; SMS/WhatsApp channel is a later phase. |
| **Interview exited while ReminderJob in flight** | Handler sees EXITED → exits quietly; job deleted. |

## 12. Acceptance criteria

1. With the app running and **no browser open**, a 1-minute test interview produces the alert email within 5 s of its deadline.
2. Unacknowledged: reminders at +60 s … +300 s, escalation at the 3rd reminder, exhausted at +360 s — each exactly once.
3. Acknowledging stops all further reminders within one cycle (no email after the ack).
4. Kill the app at the deadline, restart 3 minutes later: exactly one alert + one catch-up reminder, no duplicates.
5. After the final extension the status becomes TERMINATED with exactly one "must leave" email and a visible guard alert.
6. Replaying any job twice causes no duplicate email or status change.
7. A mail scanner `GET` on the link does **not** acknowledge.

## 13. Tests

- Unit: handlers with a fake `Clock` (every branch), token service, reminder schedule maths.
- Integration (Testcontainers + real Quartz + GreenMail SMTP): full cycle with accelerated settings (e.g. 3 s deadline, 1 s reminders) using Awaitility; restart simulation (stop/start the scheduler mid-cycle); concurrent ack + extend + exit; duplicate job firing.
- Chaos-style: kill JVM during handler transaction (verify rollback + reconcile completes).
- Load: 100 simultaneous deadlines — all alerts opened and emails queued within 5 s.

## 14. Effort

Backend ~10 d (scheduler + handlers + reconcile + ack + hardening) · Frontend (ack page, guard/interviewer status widgets) ~2 d · Tests ~5 d → **≈ 17 person-days** — the largest module; start early.
