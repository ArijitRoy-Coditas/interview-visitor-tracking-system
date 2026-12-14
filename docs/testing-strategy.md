# Testing Strategy

Goal: be sure that **no alert is lost, no alert is duplicated, no one sees data they shouldn't, and the guard screen never lies**.

## 1. Test layers

| Layer | What | Tools | Target |
|---|---|---|---|
| Unit (backend) | State machine, retry policy, reminder maths, validators, token service, CSV safety, encryptor | JUnit 5, AssertJ, Mockito, fake `Clock` | ≥ 90 % lines in `interview`, `timer`, `notification`, `privacy` packages |
| Integration (backend) | Real PostgreSQL, real Quartz, real SMTP stub, MinIO | Spring Boot Test, **Testcontainers**, **GreenMail**, **Awaitility** | Every endpoint and every transition |
| Contract/API | DTO shapes, error codes, role matrix | MockMvc/RestAssured, generated from `api-reference.md` | 100 % of endpoints × 3 roles |
| Frontend unit/component | Status chips, button enabling, countdown, forms | Vitest, Testing Library, fake timers | Key components |
| End-to-end | Real browsers, multi-role flows | **Playwright** (Chromium, WebKit, mobile viewport, fake camera) | The scenarios in §3 |
| Non-functional | Load, security, accessibility, resilience | k6/Gatling, OWASP ZAP, axe, chaos scripts | See §5 |
| UAT | Real guards, interviewers, HR | Scripted checklist + free exploration | Before pilot and before go-live |

Overall coverage target ≥ 80 % lines; but **scenario coverage matters more** than the percentage.

## 2. Testing time-based behaviour (the hard part)

1. **Inject `java.time.Clock` everywhere** — handlers and the state machine take `now` as input, so unit tests jump through hours instantly.
2. **Accelerated integration tests:** configure test settings such as `default_interview_minutes` in *seconds* (test-only unit), reminder interval 1 s, extension 3 s; run the **real Quartz** and assert with Awaitility (`await().atMost(20, SECONDS)`). Full cycle (alert → reminders → escalation → exhausted → ack → extend → terminate → exit) completes in ~30 s.
3. **Restart simulation:** stop the Quartz scheduler (and/or the Spring context) mid-cycle, advance clock, restart, assert exactly-once outcomes.
4. **Duplicate-fire tests:** invoke `DeadlineHandler`/`ReminderHandler` twice for the same input; assert one alert/one email/one status change.
5. **Concurrency tests:** N threads issue Extend/Exit/Acknowledge/Deadline simultaneously; assert invariants (§4).
6. **Property-style tests:** random sequences of commands never break invariants.

## 3. Key scenarios (E2E + integration)

| # | Scenario | Expected |
|---|---|---|
| S1 | Happy path: check-in → exit before deadline | No emails; audit shows CHECKED_IN, STARTED, EXITED |
| S2 | Deadline passes, interviewer acknowledges at +20 s, guard extends | Status OVERTIME → EXTENDED (1/2); one alert email, no reminders after ack |
| S3 | Two extensions, then third deadline | TERMINATED; one terminated email (+Admin FYI); guard red banner; extend attempt → 409 |
| S4 | Interviewer ignores everything | Reminders 1–5 at interval, escalation at #3, exhausted after #5; guard sees "contact HR"; Admin acknowledge-on-behalf enables Extend |
| S5 | Guard tries Extend before ack | 409 `EXTEND_NOT_ALLOWED` (UI button also disabled) |
| S6 | Server restart at the deadline | Alert exists once; exactly one catch-up reminder |
| S7 | Interviewer with two overruning candidates | Two alerts; separate emails; "Acknowledge all" works; each audited |
| S8 | Candidate leaves early / guard exits during reminders | Reminders stop; no further emails |
| S9 | SMTP down for 5 min during an alert | No email lost; stale reminders superseded; guard banner "email failed" if FAILED |
| S10 | Mail scanner `GET` on ack link | Nothing acknowledged |
| S11 | Old (cycle 0) link used in cycle 1 | "Outdated" page, no state change |
| S12 | Interviewer A tries to read B's candidate (API + SSE) | 403/404, no events |
| S13 | Guard double-submits check-in | One interview |
| S14 | Retention run (fake clock +91 d) | Photo deleted, PII blanked, stats intact |
| S15 | EOD auto-close | Open interviews EXITED/AUTO_CLOSED, listed in Needs review |
| S16 | Tablet offline 2 min then online | Dashboard resyncs, countdowns correct |
| S17 | `max_extensions = 0` | First deadline → TERMINATED |
| S18 | Deactivate a logged-in guard | Session ends, stream closes |

## 4. Invariants checked automatically

- `extensions_used ≤ max_extensions` always; at most one row per `(interview_id, extension_no)`.
- EXITED is terminal; no timer or email is created for an EXITED interview.
- One alert per `(interview_id, cycle_no)`; ≤ `max_reminders` reminders per alert.
- Every status change has exactly one audit entry; every audit entry corresponds to committed data.
- Every outbox idempotency key appears once.
- An interviewer-scoped query never returns rows with a different `interviewer_id`.
- No PII in logs (scan of captured logs during E2E).

## 5. Non-functional testing

| Type | Plan | Pass criteria |
|---|---|---|
| **Load** | 200 check-ins/day equivalent compressed to 10 min; 100 deadlines in the same minute; 50 SSE clients | Alerts queued < 5 s; p95 API < 300 ms; no errors |
| **Soak** | 24 h run with accelerated timers | No memory growth, no stuck `SENDING` rows, reconcile finds 0 rescues |
| **Resilience** | Kill app, kill DB connection, block SMTP, kill MinIO during check-in | Recovery without data loss or duplicate alerts; photo rollback works |
| **Security** | OWASP ZAP baseline in CI; authorisation matrix; CSRF; session fixation; upload fuzzing (polyglot, huge, EXIF); rate-limit tests; dependency scan; pen test before go-live | No high/critical findings open |
| **Privacy** | Purge tests, erasure tests, backup-restore doesn't resurrect data beyond policy, log scrub | As module 11 |
| **Accessibility** | axe in Playwright, keyboard-only run, colour-blind check of status chips | WCAG 2.1 AA, no colour-only signals |
| **Compatibility** | Chrome/Edge/Firefox desktop; iPad Safari; Android Chrome tablet and phone | All core flows pass; camera works |
| **Email rendering** | Gmail, Outlook (desktop/web), mobile mail; plain-text version | Button/link usable everywhere; SPF/DKIM/DMARC pass |

## 6. Test data and environments

- **Seed script:** 1 admin, 2 guards, 5 interviewers, 6 rooms, sample candidates with generated photos (synthetic, no real people).
- **Environments:** local (Docker Compose, Mailpit), CI (Testcontainers), staging (production-like, real SMTP to allow-listed test mailboxes only), production.
- Test mail must **never** reach real people: staging uses a catch-all/allow-list sender.
- No production data in lower environments.

## 7. CI/CD gates

1. Build + unit tests + lint + type-check (backend and frontend)
2. Integration tests (Testcontainers) + contract/authorisation matrix
3. Dependency and secret scan; SBOM generated
4. Playwright E2E smoke (S1–S5, S10, S12) on every PR; full suite nightly
5. ZAP baseline nightly
6. Deploy to staging → smoke → manual approval → production

## 8. UAT (before pilot and before go-live)

Scripted with real roles:
- **Guards:** register 10 candidates on the actual tablet (good/bad light, wrong input, double-tap), extend, exit, handle a terminated alert.
- **Interviewers:** receive and acknowledge real emails on phone and desktop (Gmail/Outlook), try ignoring one to see escalation.
- **HR/Admin:** create users, change settings, run a report, export CSV, read the audit log, erase a test candidate.
- **Ops:** restart the app during a live test interview; observe recovery.

Sign-off checklist: all S1–S18 pass in staging, UAT defects triaged, PIA signed, runbook reviewed.

## 9. Definition of done (per module)

Spec acceptance criteria met · unit + integration tests green · role matrix test updated · audit entries verified · no PII in logs · docs updated · demoed to a product owner.
