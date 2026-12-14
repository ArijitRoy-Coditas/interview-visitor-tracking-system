# Interview Visitor Tracking System — Requirements

> Status: **Draft v1** · Date: 2026-12-14 · Scope: planning only (no code yet)
>
> This is the first document in the plan. Every module `spec.md` under [`modules/`](modules/) is derived from it.
> Where the original brief was unclear, I made an **assumption** and listed it in [Section 3](#3-clarifying-questions-and-assumed-answers). Please review those first — changing one may change the plan.

---

## 1. Problem and goal

The company runs many interviews every day. Today nobody can say:

- which candidates are inside the building,
- which room each one is in,
- how long they have been inside,
- whether they have left.

**Goal:** a web application that tracks every candidate from **gate entry to gate exit**, enforces the allotted interview time with server-side timers, and alerts the interviewer by email when time runs over.

## 2. Short summary of the system

1. A **Security Guard** registers a candidate at the gate (live photo + details + interviewer + room + allotted minutes). The server stores the check-in time and a **deadline**.
2. When the deadline passes and the candidate has not been marked *Exited*, the **server** emails the assigned **Interviewer** an "interview is over time" message with an **Acknowledge** link. It re-sends every minute until acknowledged, and escalates to Admin/HR if nobody answers.
3. Only after the interviewer acknowledges can the guard **extend** the interview by 15 minutes. At most **2 extensions** are allowed. Each time an extension runs out, the alert → acknowledge → extend cycle repeats.
4. When the 2nd extension runs out, the interview becomes **Terminated**: the interviewer is emailed ("candidate must leave now") and the guard sees a high-priority alert.
5. The guard marks the candidate **Exited**, which records the exit time.
6. **Admin/HR** sees everything, manages users and settings, runs reports and exports data. Every action is written to an **audit log**.

Everything time-related runs on the **server**, so alerts fire even if every browser is closed.

## 3. Clarifying questions and assumed answers

The brief asked me to ask questions first. This session is non-interactive, so I could not wait for answers. Instead, each question below has a **default that the plan already uses**. If a default is wrong, tell me and I will update the affected specs (the last column tells you which).

| # | Question | Why it matters | Assumed default used in this plan | Affects |
|---|----------|----------------|-----------------------------------|---------|
| Q1 | How many sites / gates? How many candidates per day? | Sizing and whether we need multi-site | **One site**, 1–5 guards on shared desk devices. Up to ~200 candidates/day, ~50 inside at once, ~30 interviewers. One app instance is enough. | 11, architecture |
| Q2 | When does the countdown start, and what moves *Checked-In* → *In Interview*? | The brief lists both statuses but only one starting action | Countdown starts **at check-in** (as the brief says). Status becomes *In Interview* automatically **5 minutes** after check-in (setting `auto_start_minutes`), or sooner if the interviewer taps an optional **Start interview** button. Both are "on time" and show green. | 04 |
| Q3 | Does an extension add 15 minutes from the **old deadline** or from the **moment the guard clicks Extend**? | If the interviewer replies late, "from old deadline" could leave the candidate almost no extra time | From the **moment the guard clicks Extend** (candidate gets a real 15 min). The **allotted** time is still capped at X + 30; real wall-clock time can be longer by the acknowledgement delay. | 04, 05 |
| Q4 | How many reminders, and does it escalate? | Brief says "please define" | Initial alert + **up to 5 reminders**, one per **60 s** (6 emails max). At the **3rd reminder**, an **escalation email goes to Admin/HR** (interviewer in CC) and the guard dashboard shows "Interviewer not responding". After the 5th reminder it stops and shows **"Unacknowledged — contact HR"**. Admin/HR may acknowledge **on behalf** (audited). All numbers are admin settings. | 05, 06 |
| Q5 | Can anyone besides the assigned interviewer acknowledge? | Interviewers may be away from their phone | Only the **assigned interviewer** (via email link or dashboard) or **Admin on behalf**. No panel / backup interviewer in MVP. | 05 |
| Q6 | What if the interviewer never responds? Can the guard extend anyway? | Brief says extension needs acknowledgement | **No.** The guard cannot extend without acknowledgement. The candidate stays in *Overtime*; the guard may still mark *Exited* at any time. Admin/HR can acknowledge on behalf. The system never auto-terminates because of silence. | 04, 05 |
| Q7 | Is acknowledgement needed after the 2nd extension runs out? | Brief says it goes straight to *Terminated* | **No.** It becomes *Terminated* immediately and sends the "must leave now" email (no acknowledge needed). The guard alert stays until *Exited*. Admin gets an FYI copy (setting). | 04, 05 |
| Q8 | Guard forgets to mark exit | Data quality | No auto-exit during the day. Interviews still open at **23:30** (setting `eod_close_time`) are closed as **AUTO_CLOSED**, flagged in reports, and listed in an Admin "needs review" list. A guard can also **Mark Exit** for a past time (adds a note, audited). | 04, 09 |
| Q9 | Candidate leaves early | Normal case | Guard clicks **Mark Exit** any time; timers and reminders stop immediately. Stored as `exit_type = NORMAL` plus the `status_at_exit` (so reports can tell early / overtime / terminated exits apart). | 04 |
| Q10 | Same room used by two candidates? | Panel/group interviews exist | **Warn but allow** (guard confirms). Setting `room_double_booking` = `WARN` (or `BLOCK`). | 03 |
| Q11 | Login method | Security and effort | **Local accounts** (email + password), one role per user. HR and Admin are **the same role** (`ADMIN`). SSO (Google/Azure AD) is a later phase. | 01 |
| Q12 | Email provider | Delivery reliability | Behind an `EmailSender` interface. **SMTP** (company relay) in MVP; **Amazon SES** adapter in Phase 3. | 06 |
| Q13 | Photo storage and hosting | Privacy and cost | **S3-compatible object storage** (MinIO on-prem or S3), private bucket, encrypted. App ships as Docker images (cloud-agnostic). | 11 |
| Q14 | Retention period and legal basis | Privacy | **90 days** for photo and personal data, then purged. Audit log and anonymised statistics kept **1 year**. Consent notice shown at the gate. Applicable law to be confirmed with Legal (e.g. India DPDP Act 2023 / GDPR if relevant). | 11 |
| Q15 | Other channels (SMS, WhatsApp, Slack) | Alert reliability | **Email only** in MVP. Channel interface kept open for later. | 06 |
| Q16 | Language and time zone | UI + timestamps | English only. Times stored in UTC, shown in a configurable company time zone (default `Asia/Kolkata`). | 02 |
| Q17 | Does HR pre-register interviews before the day? | Faster check-in | **Not in MVP.** The guard types the details. Pre-registration list is a Phase 3 idea. | build plan |

## 4. Users and roles

| Role | Who | Can do | Cannot do |
|------|-----|--------|-----------|
| `GUARD` | Security guard at the gate | Register candidates, see live list of candidates inside, extend (after ack), mark exit | See reports, manage users, change settings, see old/purged candidate data |
| `INTERVIEWER` | Employee who interviews | See **own** candidates, acknowledge overtime alerts, optionally "Start interview", see own history | See other interviewers' candidates, extend, exit |
| `ADMIN` | Admin / HR | See everything, manage users and rooms, settings, reports, export, audit log; **exceptions that change interview data:** acknowledge an alert **on behalf** of an interviewer and **force-exit** a stale interview (both need a note and are audited) | Check in candidates, extend, edit or delete audit entries |

Each role sees **only its own dashboard and data**. This is enforced on the **server** for every request, not just by hiding screens.

## 5. Core workflow (functional requirements)

### 5.1 Check-in (Guard)
- **FR-CI-1** Capture a live photo with the device camera (webcam or phone). Fallback: choose/take a photo via file input on mobile.
- **FR-CI-2** Fields: candidate name*, phone*, email*, ID proof type/number (optional), position applied for*, assigned interviewer*, interview room*, allotted minutes* (prefilled from setting `default_interview_minutes`, default 60).
- **FR-CI-3** On save the server records `checked_in_at` and `deadline_at = checked_in_at + allotted`, then schedules the timer.

### 5.2 Overtime alert (System → Interviewer)
- **FR-AL-1** At `deadline_at`, if status is not *Exited*, open an **alert** and email the interviewer with a one-click **Acknowledge** link.
- **FR-AL-2** Repeat per Q4 until acknowledged, escalated, or exhausted.
- **FR-AL-3** Acknowledgement is recorded with time, method and who.

### 5.3 Extension (Guard)
- **FR-EX-1** *Extend* is enabled only if: alert acknowledged **and** `extensions_used < max_extensions` **and** status is *Overtime*.
- **FR-EX-2** Extension length = `extension_minutes` (default 15). Max = `max_extensions` (default 2).
- **FR-EX-3** When an extension runs out, repeat 5.2.
- **FR-EX-4** When the last allowed extension runs out → **Terminated**, email interviewer, guard high-priority alert.

### 5.4 Check-out (Guard)
- **FR-CO-1** *Mark Exit* records `exited_at` and stops all timers/reminders.
- **FR-CO-2** Status order: Checked-In → In Interview → Overtime → Extended (1/2) → Terminated → Exited.

### 5.5 Dashboards
- **Guard:** live list of candidates inside — photo, room, interviewer, countdown, colour-coded status (green on time / amber overtime / red terminated), **Extend** and **Mark Exit** buttons.
- **Interviewer:** today's candidates, pending acknowledgements, history.
- **Admin:** all candidates; filters by date/interviewer/status; reports (average interview duration, overtime count, terminated count); CSV/Excel export; user management; settings.
- **Audit log:** every action with timestamp and actor.

## 6. Non-functional requirements

| Area | Requirement |
|------|-------------|
| Timers | Run on the **server**, survive restarts, never depend on a browser being open |
| Email | Reliable with retry; every email attempt logged |
| Security | Secure login, role-based access control on every endpoint, brute-force protection |
| Privacy | Photos and personal data stored securely and encrypted; defined retention and automatic purge |
| Devices | Works on desktop and on tablet/phone at the security desk (responsive, touch-friendly, camera over HTTPS) |
| Real time | Dashboards update live (SSE) with no manual refresh |
| Accuracy | Alert latency target: email queued within **5 s** of the deadline; delivered within **60 s** in normal conditions |
| Availability | Target 99.5% during office hours; after downtime, overdue alerts fire on restart |
| Auditability | Audit log is append-only |

## 7. Technology decisions (summary)

Full reasoning is in [docs/architecture.md](docs/architecture.md).

| Area | Choice | Notes |
|------|--------|-------|
| Backend | Java 21 + Spring Boot 3 (Maven) | As preferred |
| Database | PostgreSQL 16 | As preferred |
| **Scheduler** | **Quartz, JDBC store (clustered), in the same PostgreSQL** | **Recommended** over plain Spring `@Scheduled` (not persistent) and Redis delay queue (extra infra, extra failure mode). A reconciliation job adds a safety net. |
| Email | SMTP first, behind an interface; SES later | Transactional **outbox** table gives retry + log |
| Frontend | React + TypeScript + Vite | Responsive, PWA-friendly |
| Real time | **Server-Sent Events (SSE)** | One-way push is all we need; works with cookie sessions |
| Photos | S3-compatible private bucket (MinIO or S3) | Served through short-lived signed URLs |
| Auth | Spring Security, HttpOnly session cookie + CSRF | Simpler and safer than JWT for this app |
| Migrations | Flyway | |
| Packaging | Docker Compose (app, Postgres, MinIO, mail catcher in dev) | |

**Changes from the brief:** none to the stack — only the choice of Quartz is a recommendation inside the options you gave. Redis is **not** needed for the MVP.

## 8. Module list

Each module has its own `spec.md` (purpose, user stories, rules, tables, APIs, class design, edge cases, acceptance criteria, effort).

| # | Module | Spec |
|---|--------|------|
| 01 | Authentication, roles and user management | [spec](modules/01-auth-and-users/spec.md) |
| 02 | Settings and rooms | [spec](modules/02-settings-and-rooms/spec.md) |
| 03 | Candidate check-in and photo capture | [spec](modules/03-candidate-checkin/spec.md) |
| 04 | Interview lifecycle (state machine, extend, exit) | [spec](modules/04-interview-lifecycle/spec.md) |
| 05 | Timers, overtime alerts and acknowledgement | [spec](modules/05-timer-and-alerts/spec.md) |
| 06 | Email notifications (outbox, retry, log) | [spec](modules/06-notifications-email/spec.md) |
| 07 | Real-time updates (SSE) | [spec](modules/07-realtime-updates/spec.md) |
| 08 | Dashboards (Guard, Interviewer, Admin UI) | [spec](modules/08-dashboards/spec.md) |
| 09 | Reports and export | [spec](modules/09-reports-and-export/spec.md) |
| 10 | Audit log | [spec](modules/10-audit-log/spec.md) |
| 11 | Privacy, security and data retention | [spec](modules/11-privacy-and-retention/spec.md) |

Cross-cutting documents: [architecture](docs/architecture.md) · [database schema](docs/database-schema.md) · [API reference](docs/api-reference.md) · [edge cases](docs/edge-cases.md) · [build plan](docs/build-plan.md) · [testing strategy](docs/testing-strategy.md).

## 9. Out of scope (for now)

Multi-site/multi-tenant, panel interviews with several interviewers, SMS/WhatsApp/Slack alerts, HR pre-registration of interviews, visitor badges/QR printing, face recognition, SSO, mobile native apps, localisation.

## 10. How the plan maps to the 13 items you asked for

| # | You asked for | Where |
|---|---------------|-------|
| 1 | Clarifying questions | [Section 3](#3-clarifying-questions-and-assumed-answers) |
| 2 | Short summary | [Section 2](#2-short-summary-of-the-system) |
| 3 | User stories per role | Each module spec, section "User stories" |
| 4 | State diagram | [Module 04](modules/04-interview-lifecycle/spec.md) |
| 5 | Sequence diagram | [Module 05](modules/05-timer-and-alerts/spec.md) |
| 6 | Database schema | [docs/database-schema.md](docs/database-schema.md) (+ per-module tables) |
| 7 | API endpoints | [docs/api-reference.md](docs/api-reference.md) (+ per-module lists) |
| 8 | Timer and reminder design, failure handling | [Module 05](modules/05-timer-and-alerts/spec.md) |
| 9 | Low-level design (Java classes) | Each module spec, section "Low-level design" |
| 10 | Edge cases | [docs/edge-cases.md](docs/edge-cases.md) (+ per module) |
| 11 | Security and privacy | [Module 11](modules/11-privacy-and-retention/spec.md), [Module 01](modules/01-auth-and-users/spec.md) |
| 12 | Phased build plan and estimates | [docs/build-plan.md](docs/build-plan.md) |
| 13 | Testing strategy | [docs/testing-strategy.md](docs/testing-strategy.md) |
