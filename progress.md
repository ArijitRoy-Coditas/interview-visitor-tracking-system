# Implementation Progress — pick up here

> Last updated: 2026-12-15 (session 8: Module 11, System health screen, Dockerfiles, README, final run; session 7: Module 09 Reports and export; session 6: Module 08 Admin dashboard; session 5: tests and screens for modules 01-04, 06, 10). **Working method: one module spec per session**; a module is "complete" only when its backend runs, its tests pass, its frontend exists and its spec's acceptance criteria are ticked off.
> Build: `scripts/mvn.sh -q -B -DskipTests package` is green. Docker infra (postgres :5434, mailpit :8025) is expected to be running (`docker compose up -d`).
> **STATUS: ALL MODULES COMPLETE (01-11) + System health screen + Dockerfiles + README.** What is still open: see §7.

## 0. Module status board

| Module | Status |
|---|---|
| **05 Timers, alerts, acknowledgement** | **Complete for MVP** — see §0.1 (a few documented deviations/gaps) |
| **01 Auth/users** | **Complete for MVP**: tests (lockout, invites, tokens, policy, HTTP flow) + Login / Forgot / Set-password (invite and reset links) / Change-password screens + Admin Users screen. See §0.4 |
| **02 Settings/rooms** | **Complete for MVP**: tests + Admin Settings and Rooms screens |
| **03 Check-in & photo** | **Complete for MVP**: validation / duplicate-rule / room-rule / idempotency / concurrency / photo tests, WebP accepted, S3 adapter (`app.storage.type=s3`), camera check-in UI. Gaps in §0.4 |
| **04 Interview lifecycle** | **Complete for MVP**: full state-machine matrix + command-service tests; Guard dashboard (extend / exit / terminated banner) and Interviewer dashboard (acknowledge / start / left flag / history) |
| **06 Email** | **Complete for MVP**: RetryPolicy / outbox / worker / admin controller / template tests + Admin Email log screen (detail, resend) |
| **10 Audit log** | **Complete for MVP**: search / export / append-only tests + Admin Audit log screen (filters in URL, CSV export) |
| **07 Realtime updates (SSE)** | **Complete for MVP** — see §0.3 |
| **08 Dashboards** | **Complete for MVP**: Guard + Interviewer dashboards (session 5) and the Admin dashboard (session 6: KPI tiles, filterable/sortable interview table, needs-review, detail drawer with on-behalf acknowledge and force exit). See §0.5 |
| **09 Reports and export** | **Complete for MVP**: summary / by-interviewer / by-room / by-position / by-day / response-times + CSV and XLSX export (streamed, audited, 50 000-row cap) + Admin Reports screen. See §0.6 |
| **11 Privacy/retention** | **Complete for MVP** — see §0.7 |
| **System health screen** (gap from Module 05) | **Done** (session 8): `/admin/health`, see §0.8 |
| **Dockerfiles + full-stack compose, README** | **Done** (session 8), see §0.8 |

### 0.1 Module 05 acceptance criteria (spec §12) — results
| # | Criterion | Result |
|---|---|---|
| 1 | Alert email within 5 s of deadline, no browser open | PASS (`scripts/e2e/module05.mjs`, S1) |
| 2 | Reminders 1..5, escalation at #3, exhausted after last interval, each exactly once | PASS (S1) |
| 3 | Acknowledging stops further reminders | PASS (S2) |
| 4 | Kill app mid-alert / before deadline, restart later: one alert, one catch-up reminder, no duplicates | PASS (`scripts/e2e/module05-restart.mjs`, scenarios A and B) |
| 5 | After the final extension: TERMINATED, exactly one "must leave" email (+ admin FYI), no alert cycle | PASS (S1b) |
| 6 | Replaying a job twice: no duplicate email / state change | PASS at unit level (`DeadlineHandlerTest`, `ReminderHandlerTest`); not e2e |
| 7 | Mail-scanner GET does not acknowledge | PASS (S1 + `AckPage.test.tsx`) |

Also verified: acknowledge-all, admin-on-behalf (note required), dashboard acknowledge, outdated/exited/terminated link states, unknown token -> 404, role checks (guard 403 on ack/admin endpoints, other interviewer 404), inactive interviewer => Admin emailed at first alert, `emailFailed` flag on the guard card, metrics (`/actuator/metrics/alerts_opened|reminders_sent|timers_overdue_count`, Admin only), health.
Tests: 29 backend unit tests (`mvn test`), 17 frontend tests (`npx vitest run`), 3 e2e scripts in `scripts/e2e/` (`module05.mjs`, `module05-restart.mjs`, `module05-extras.mjs`; shared `lib.mjs`).

**Module 05 known gaps / deviations (decide later):**
- Quartz does not retry a failed job; the 30 s (configurable) reconcile loop is the retry. Handler exceptions are logged and counted in `handler_errors`.
- Reconcile does not use `FOR UPDATE SKIP LOCKED`; safety comes from row locks + idempotent handlers.
- End-of-day close is a Spring `@Scheduled` state-based job (`EndOfDayCloser`), not a Quartz cron.
- Not done: 100-simultaneous-deadlines load test; "kill the JVM inside a handler transaction" chaos test; Testcontainers/GreenMail integration tests (the e2e scripts against the real stack replace them); Admin "system health" screen (needs the Admin UI, Module 08); guard/interviewer dashboards that *use* `AlertStatus` (Module 08).
- `app.time-scale` is a TEST-ONLY hook; `org.quartz.scheduler.idleWaitTime=1000` is required (see comment in application.yml) because triggers are stored inside a Spring transaction.

### 0.3 Module 07 (Realtime / SSE) — done in session 4
**Backend** (`com.coditas.visitortracker.realtime`): `SseController` (`GET /api/events/stream`, `SseEmitter(0L)`, `Last-Event-ID`, `X-Accel-Buffering: no`), `SseHub` (registry + ring buffer, per-subscriber bounded queue drained on virtual threads so publishing never blocks; slow/broken client dropped; max 5 streams/user, oldest closed), `EventRingBuffer` (1000 events; ids start at epoch-millis*1000 so an id from before a restart => `resync`), `Audience`/`AudienceMatcher`, `RealtimePublisher` (AFTER_COMMIT listeners for `InterviewEvent`/`AlertEvent`/`EmailFailedEvent`; payload is the current `InterviewCard` read at publish time; `interview.updated` coalesced per interview within 200 ms), `HeartbeatScheduler` (20 s comment + closes streams whose session no longer exists), `SessionClosedListener`. Auth additions: `SessionsRevokedEvent` (from `SessionRevoker`), `SessionEndedEvent` (from logout).
**Frontend** (`frontend/src/live/`): `useLiveEvents` (EventSource, backoff 1s->30s only when the browser gives up, reload on resync/reconnect/tab visible, "offline" after 30 s + 15 s polling), `serverClock.ts` (`useServerClock`, `secondsUntil`), `liveCache.ts` (`patchCardList`, version-aware), `components/LiveIndicator.tsx`. **Convention for Module 08:** snapshot queries must use a key starting with `['live', ...]`; arrays of cards in such queries are patched automatically, an unknown card triggers a reload. Guard UI must hide `EXITED` cards itself. The hook is not mounted anywhere yet (no authenticated shell/dashboards).
**Tests:** 27 new backend unit tests (`AudienceMatcherTest`, `EventRingBufferTest`, `SseHubTest`, `RealtimeMappingTest`; 56 total), 14 new frontend tests (31 total), e2e `scripts/e2e/module07.mjs` (needs the time-scale backend, ~60 s).
| # | Spec §12 criterion | Result |
|---|---|---|
| 1 | Check-in visible to Guard + Interviewer < 1 s | PASS (e2e S1) |
| 2 | Interviewer A never receives B's events | PASS (e2e S1/S3 + `SseHubTest`) |
| 3 | Offline 2 min then back: correct without reload | PASS at protocol level (replay / `resync` e2e S3, hook tests for resync + polling); the Playwright browser offline/online test is **not** written |
| 4 | Terminated reaches guard < 2 s | PASS (e2e S4) |
| 5 | Deactivating a user closes the stream | PASS (e2e S7; logout too) |
Gaps: no `email.failed` e2e (needs a failing SMTP; audience unit-tested); idle-expiry closing is done by the heartbeat sweep (<= 20 s), not e2e-tested; Phase-3 multi-instance `LISTEN/NOTIFY` (FR-RT-9) not built.
**Lesson:** Spring Session's `SessionDeletedEvent` was NOT delivered to an `@EventListener` on logout here, so closing streams relies on our own events + the sweep, not the library event (the listener for it is kept, harmless).

### 0.4 Session 5 — what was finished and how it was verified
**Verified:** `scripts/mvn.sh test` = 667 tests, 0 failures (DB-backed tests use database `visitor_tracker_test` on the dev Postgres server and skip when it is unreachable; `adobe/s3mock` test skips unless `S3_TEST_ENDPOINT` answers). Frontend: `npx vitest run` = 154 tests / 18 files, `npm run build` green. `scripts/e2e/modules-ui-backend.mjs` against the real stack = 53/53 PASS (invite -> set password -> login, lockout 423 + admin unlock, role walls, settings, rooms, lifecycle lists, WebP check-in, email log + resend, audit search + CSV). `scripts/e2e/ui-smoke.mjs` drives real Chrome with a fake camera: admin screens, camera check-in (with the room-in-use confirm), guard dashboard, interviewer dashboard, live removal on exit — all PASS (needs `playwright-core`, not a project dependency).
**New backend:** `dashboard/DashboardController` (`GET /api/guard/interviews`, `GET /api/interviewer/interviews?scope=active|history`), `photo/S3ObjectStore` + `ObjectStoreConfig` (AWS SDK v2; `app.storage.*`), WebP via `com.twelvemonkeys.imageio:imageio-webp`.
**Production bugs the new tests found and fixed:** (1) `AuthService.resetPassword` burned the one-time token when the new password was too weak (now one transaction); (2) `CheckInService` advisory lock covered only the phone, so two check-ins with different phones but the same email could both succeed (now locks phone + email); (3) `ROOM_CONFLICT_CONFIRMED` was audited even when the room was free; (4) `AuditController` action filter broke on spaces / empty items.
**Known gaps / deviations (decide later):**
- Photo object key is `photos/{uuid}.jpg` (spec says `photos/{yyyy}/{mm}/{uuid}.jpg`); no 30/min check-in rate limit; optimistic `STALE_VERSION` (FR-LC-9) not implemented (extend double-click is made safe by `expectedExtensionsUsed`); duplicate/room rules run before photo validation (a bad photo to an occupied room gives 409, not 415).
- S3 adapter was verified against a mocked client and `adobe/s3mock`, NOT against MinIO / real AWS (MinIO images could not be pulled). The packaged fat jar was smoke-run on the local store; WebP inside the fat jar was exercised by the e2e (PASS).
- Frontend: no Playwright/real-device camera test (only Chrome fake device); interviewer history uses Previous/Next (no total) and shows times in the browser time zone, filters by check-in date in the company zone; no virtualised list for 40+ guard cards; `GET /api/admin/users` is unpaged; settings PUT errors come back as one flattened message.
- Still **not started** at the end of session 5 (08 and 09 are done since): 11 Privacy/retention, Dockerfiles. The e2e scripts leave demo data behind in the dev DB (extra "Ivy Invitee" users, rooms named `Room <stamp>`).

### 0.5 Session 6 — Module 08 Admin dashboard (done; one module per session)
**Backend** (`com.coditas.visitortracker.dashboard`): `AdminDashboardController` + `AdminInterviewService` (JdbcClient, reuses `InterviewCardService` so rows are the same `InterviewCard` as everywhere). Endpoints, filters, sort whitelist and definitions are in `docs/api-reference.md` ("Dashboards — Module 08"). Decisions you may want to revisit:
- KPI `overtime` = status OVERTIME only (matches the Guard counter); `emailsFailed` = FAILED emails of the last 7 days with no later re-send that is PENDING/SENDING/SENT (a re-send that fails again makes original + copy count twice); the tile links to the Email log (`/admin/emails?status=FAILED`), because a failed invite has no interview and could never appear in Needs review.
- Needs-review looks at interviews *checked in* during the last `days` (default 7, max 90). There is no "dismissed/resolved" state: an item stays while it is inside the window.
- Endpoint names differ from the spec (`/api/guard/interviews`, `/api/interviewer/interviews`), noted in the API reference.
- Detail shows phone/email to Admin without an audit entry (spec §6); the ID number is only ever the last 4 digits (full reveal is Module 11).
**Frontend** (`frontend/src/pages/admin/dashboard/`): `AdminDashboardPage` (`/admin`, nav item "Dashboard"; the old redirect to Users is gone), `KpiTiles` (each tile links to the matching filtered view; attention = icon + thick border), `FilterBar`, `InterviewRowsTable` (sortable headers, `aria-sort`, live countdown), `InterviewDrawer` (photo/initials, contact, histories, timeline, **Acknowledge on behalf** and **Force exit**, both via `NoteDialog` with a mandatory reason, not optimistic), `adminFilters.ts` (all table state lives in the URL: `from,to,interviewerId,roomId,status,q,sort,page,tab,days,iv` so a view or an open drawer can be bookmarked). Snapshot queries use keys `['live','admin',...]` (objects, so the live hook never "patches" them); `useAdminLiveRefresh` coalesces a burst of events into one reload after 400 ms. Also: `format.ts` (`dateTime` 24-hour company zone, `todayIn`, `initials`), `theme.ts` (see below), Email log reads `?status=`.
**Accessibility fix found by axe:** MUI's default warning (#ed6c02) and info (#0288d1) fail 4.5:1 as text; `theme.ts` now uses #b45309 / #01579b (guarded by `theme.test.ts`). Tile links have no `aria-label` (label-in-name rule).
**Verified:** backend `scripts/mvn.sh test` = 689 tests, 0 failures (22 new: `AdminDashboardControllerTest` - role wall, KPI definitions incl. company-day and failed-email resolution, every filter, LIKE escaping, tz date ranges, sort whitelist/400s, stable paging, needs-review reasons/window, detail with purged candidate). Frontend `npx vitest run` = 203 tests / 21 files (49 new, incl. the tablet fixes below), `npm run build` green; mutation-checked (breaking the range check, the mandatory note, or page reset makes tests fail). Real stack: `scripts/e2e/module08.mjs` ALL PASS (backend with `APP_BOOTSTRAP_SEED_DEMO=true`); `scripts/e2e/ui-admin-dashboard.mjs` 26/26 in real Chrome (needs the time-scale backend, `npx vite`, `playwright-core`); `ui-smoke.mjs` still 9/9 (its landing step now expects the dashboard). axe-core (WCAG 2.0/2.1 A+AA) = 0 violations on login, admin dashboard (rows with CHECKED_IN/OVERTIME and flags), drawer, on-behalf dialog, needs-review, admin on a 390 px phone, guard dashboard, interviewer dashboard (ad-hoc script, not committed).
| # | Spec §9 criterion | Result |
|---|---|---|
| 1 | Guard list: photo, room, interviewer, countdown, colour+icon+text status, most urgent first | PASS (session 5 tests + e2e) |
| 2 | Extend disabled until acknowledged, with the reason | PASS (session 5) |
| 3 | Terminated banner < 2 s and sticky | PASS (Module 07 e2e S4 + guard tests) |
| 4 | Interviewer sees only own (API and UI) | PASS (API tests, `module08.mjs`, UI) |
| 5 | Admin filters date range + interviewer + status with correct counts | PASS (22 backend tests, `module08.mjs`, UI) |
| 6 | Usable on 10" tablet and 6" phone; Lighthouse a11y >= 90 | PASS (verified after the first pass of this session): Lighthouse 12.8.2 on the logged-in Admin, Guard and Interviewer dashboards at phone (412x823), tablet (800x1280) and desktop = accessibility 100 and best-practices 100 on all nine runs; tablet layout (800x1280 and 1280x800, touch emulation) has no horizontal page scroll and no control under 44 px |
**Found by the tablet/Lighthouse pass and fixed (all in session-5 Guard/shell code):** (1) the Guard page scrolled sideways by 47 px on a portrait tablet: the screen-reader-only "Open details" span used `sx={{ width: 1, height: 1 }}`, and in MUI `sx` a value of 1 means 100%, so its box stretched past the viewport even though it was clipped; now `'1px'`; (2) Lighthouse `heading-order` on Guard: card titles were h3 under the h1, now h2; (3) the account-menu button was 40x40 px on every page, now 48x48. Regression tests added for all three (203 frontend tests now). The 21 px "input" hits in the tablet script are MUI's hidden select inputs, not controls.
**Known gaps (decide later):** no virtualised list for 40+ guard cards; no PWA manifest; Admin table is not virtualised (paged at 25); Playwright/axe scripts are not project dependencies (`npm i --no-save playwright-core axe-core` in the project root - install both in ONE command, installing one prunes the other); `GET /api/admin/users` and `/api/admin/rooms` feed the filters unpaged.
**Lessons:** in MUI `sx`, `width: 1` is 100% (use `'1px'`), and a clipped element still takes layout width, so only a real pixel size avoids page overflow; Java text blocks strip trailing spaces (a `AND ` before a concatenation became `ANDe`); Jackson is `non_null`, so tests assert absent fields with `doesNotExist()`; while a MUI Drawer is open everything behind it is `aria-hidden`, so Playwright role locators cannot see the table (assert inside the drawer, or close it first); wait for the drawer's slide-in (~300 ms) before screenshots/geometry checks; the browser e2e login limit (20 / 10 min) means restarting the backend between runs; the minimum allotted time is 5 minutes, so overtime in e2e needs `APP_TIME_SCALE=30`.

### 0.6 Session 7 — Module 09 Reports and export (done; one module per session)
**Backend** (`com.coditas.visitortracker.report`): `ReportFilter` / `ReportScope` (range validation: required, ordered, <= 366 days; boundaries are company-zone midnights converted to UTC, so a 23 h or 25 h day is right), `ReportQueryService` (one CTE `iv` = filtered interviews + `al` = alerts per interview, shared aggregate list; `percentile_cont` for median/p90; by-day zero-filled in Java), `ReportController` (`/api/admin/reports/*`), `ExportService` (validate -> count -> 413 over 50 000 -> audit `EXPORT_CREATED` -> stream), `ExportController` (`GET /api/admin/exports/interviews`), `export/{ExportWriter, CsvExportWriter, XlsxExportWriter}`. `AdminInterviewService.parseStatuses` became public (shared). Definitions, columns and error codes: `docs/api-reference.md` ("Reports and export — Module 09"). Decisions you may want to revisit:
- Average duration = `exit_type = NORMAL AND NOT exit_time_backdated`; everything else that exited is `excluded` (the same set as the dashboard's auto-closed / forced / back-dated needs-review reasons) and is shown as a count next to the average. Terminated-then-exited interviews are NORMAL exits and are included.
- Added `by-position` (positions are grouped case-insensitively and trimmed; the label is the alphabetically first spelling) and `Current status` as a last export column (the spec's "flagged open"); `Ack time (s)` is the first acknowledged alert of the interview.
- The export is audited **before** streaming (so an aborted download is still on record); a refused one (400/413) is not. `rows` in the audit entry is the count at that moment.
- The export streams from a dedicated `JdbcTemplate` (fetch size 500) inside a read-only transaction; a client that disconnects aborts the read.
**Frontend** (`frontend/src/pages/admin/reports/`): `ReportsPage` (`/admin/reports`, nav item "Reports"; filters in the URL: `from,to,interviewerId,roomId,status,position,by`; default = last 30 days in the company zone; a scope line shows range, day count, time zone and filters; six tiles with a definition tooltip each, keyboard reachable; line chart per day with a "Show as table" alternative, hour-of-day columns, extension bars, breakdown tabs with bar + table, response times, Export panel), `reportFilters.ts`, `reportApi.ts` (download through `fetch`, so a refusal is a readable message and not a JSON file; buttons are disabled up front above 50 000 interviews), `charts.tsx` (three small dependency-free charts; no charting library was added). While the range is invalid nothing is shown (the previous result is not allowed to leak through as placeholder data).
**Verified:** backend `scripts/mvn.sh test` = 729 tests, 0 failures (40 new: `ReportControllerTest` golden dataset of 10 hand-calculated interviews incl. the company-midnight and daylight-saving boundaries, filters, validation, purged candidates, no-data nulls, role wall; `ExportControllerTest` columns, BOM/UTF-8, injection, contact option, purged, XLSX typed cells and no formulas, row cap 50 001 vs 50 000, audit; `CsvSafeTest`; `ReportPerformanceTest` 70 000 interviews + alerts: every report 58-957 ms, limit 3 s). Frontend `npx vitest run` = 223 tests / 23 files (22 new), `npm run build` green. Mutation-checked (counting back-dated exits as normal, or lifting the row cap, makes tests fail). Real stack: `scripts/e2e/module09.mjs` ALL PASS with the backend on **-Xmx192m** (role wall, real check-ins, validation, CSV/XLSX content, audit, 50 001 rows -> 413, 50 000 rows exported as CSV in 1.4 s and as XLSX in 3 s; it seeds the bulk rows through `docker exec ... psql` and deletes them again); `scripts/e2e/ui-reports.mjs` in real Chrome ALL PASS (tiles, Tab-key definition, URL filters, invalid range, three real downloads + audit, axe WCAG A/AA = 0 violations on desktop and 390 px phone, 800 px tablet and 390 px phone without sideways page scrolling).
| # | Spec §11 criterion | Result |
|---|---|---|
| 1 | Numbers match a hand-calculated sample of 10 interviews | PASS (golden dataset test) |
| 2 | Average excludes auto-closed/forced exits and says how many | PASS (API `excluded`, tile text, tests) |
| 3 | CSV opens correctly in Excel; `=HYPERLINK(...)` arrives as text | PASS for BOM + UTF-8 bytes and the quote prefix (unit, e2e, browser download); **not opened in Excel itself** |
| 4 | Export respects filters and the row cap; audit entry | PASS |
| 5 | Interviewer/Guard get 403 | PASS (all 7 endpoints) |
**Known gaps (decide later):** no Testcontainers (the DB tests use the dev Postgres like the others); the streaming memory test is the e2e under -Xmx192m, not a JUnit test; no async export / emailed link (spec Phase 3); the charts have native tooltips (`<title>`) but no crosshair; the line chart scrolls sideways on a phone instead of shrinking; `AuditLogPage` and the dashboard `FilterBar` still debounce free text with an effect on a debounced copy, which ignores "reset, then type the same text within 300 ms" (the Reports page was fixed, see `typed()` in `ReportsPage.tsx`); e2e scripts leave "E2E09 ..." / "UI09 ..." candidates behind in the dev DB.
**Lessons:** `percentile_cont` needs `double precision` (cast `EXTRACT(EPOCH ...)::float8`, PG14+ returns numeric); an untyped bind parameter in `CASE WHEN ? IS NULL` fails ("could not determine data type"), cast it; a TanStack `placeholderData: p => p` keeps showing the previous result for a disabled query, so hide data explicitly when inputs are invalid; a sideways-scrolling table container needs `tabIndex=0` + `role="region"` + a label (axe `scrollable-region-focusable`); an e2e script that runs near midnight must take "today" from the company zone, not `toISOString()`; MUI tooltips open on keyboard focus only for real key presses, not for `element.focus()`.

### 0.7 Session 8 — Module 11 Privacy and retention
**Backend** (`com.coditas.visitortracker.privacy`): `RetentionService` (`findDue`, `purgeCandidate` in two steps: delete photo, then ONE transaction that blanks PII, sets `purged_at`, blanks related e-mails (recipients, subject, bodies, attempt texts; PENDING/SENDING become SUPERSEDED) and audits `DATA_PURGED` / `CANDIDATE_ERASED`; `run` in batches of 100, stops at the first error and reports; audit-log purge via `set_config('app.audit_purge','on',true)`; `status`), `RetentionJob` (state-based: a 60 s tick runs the nightly purge once per company-zone 02:00 boundary, read from the audit log, so it catches up after downtime), `OrphanPhotoSweeper` (photo objects without a candidate row, older than 24 h; `ObjectStore.listEntries()` adds ages, Local + S3 implement it), `PrivacyAdminController` (erase, audited ID-number reveal, retention-status, retention-run?dryRun, plus `GET /api/admin/privacy/candidates?q=` search used by the screen). `EmailAdminController.resend` refuses a purged mail (409 `EMAIL_PURGED`). Existing code already treated purged candidates correctly (cards "Purged", no photo URL, export "Purged", reports keep counting); tests now pin that.
**Frontend:** `/admin/privacy` (nav "Privacy"): status panel, dry run, run with confirmation, search, erase with mandatory reason (>= 3 chars), ID-number reveal behind a warning, number removed from the DOM on close. Email log disables Resend for purged mails. `NoteDialog` got `minLength`.
**Tests:** backend `RetentionServiceTest` (23), `PrivacyAdminControllerTest` (17), `IdNumberExposureTest` (3, source scan: only the privacy controller may call `decrypt`), `NoPersonalDataInLogsTest` (2). Frontend `PrivacyPage.test.tsx` (12) + 1 email-log test. Mutation-checked (cut-off off by one day, "still inside" guard removed, ciphertext kept, reveal not audited: each made a test fail; restored). E2E: `scripts/e2e/module11.mjs` ALL PASS on the real stack (incl. log scan with `E2E_BACKEND_LOG`), `scripts/e2e/ui-privacy.mjs` ALL PASS in real Chrome (axe WCAG A/AA = 0 violations on page, dialogs, phone; tablet/phone no sideways scroll). `scripts/restart-backend.sh` restarts the backend by PID.
| # | Spec §12 criterion | Result |
|---|---|---|
| 1 | 91-day-old candidate: no photo, "Purged", no phone/email/ID after the run; still counted in reports | PASS (service test, e2e) |
| 2 | Guard cannot get an exited candidate's photo | PASS (404; test + e2e) |
| 3 | ID number unreadable in the DB; UI shows last 4 | PASS (raw column test + e2e; only the audited endpoint reveals it) |
| 4 | No PII in logs during a full run | PASS (`NoPersonalDataInLogsTest` + e2e log scan) |
| 5 | Photo URLs stop working without a session / after 60 s | PASS in the "authorised endpoint" form the spec allows: there are no signed or permanent URLs, only the session-bound `no-store` endpoint (401 without a session) |
| 6 | Purge runs and erasures in the audit log with counts | PASS (`RETENTION_RUN` with counts, `DATA_PURGED`, `CANDIDATE_ERASED` with reason) |
**Deviation:** the nightly job is a state-based minute tick, not a cron, because the company time zone is a database setting.

### 0.8 Session 8 (continued) — System health screen, Dockerfiles, README
**System health** (`frontend/src/pages/admin/health/SystemHealthPage.tsx`, route `/admin/health`, nav "System health"): four panels (overall status + components from `/actuator/health`, a 503 body is shown not treated as an error; timers/scheduler from `/api/admin/system/timers` with an overdue warning; the Module 05 counters `alerts_opened, reminders_sent, escalations, alerts_exhausted, handler_errors, timers_overdue_count` from `/actuator/metrics/*`; email outbox counts from `/api/admin/emails/stats` with a FAILED link). Each panel fails alone; refresh button + 15 s auto refresh. Vite proxies `/actuator`. 8 vitest tests, mutation-checked; `scripts/e2e/ui-system-health.mjs` drives real Chrome (axe, tablet, phone).
**Docker** (`backend/Dockerfile`, `frontend/Dockerfile`, `frontend/nginx.conf.template`, compose `--profile full`): multi-stage Maven -> `eclipse-temurin:21-jre` (non-root, headless, `/data/photos` volume, healthcheck); node build -> nginx with `/api` and `/actuator` proxy, SSE location with `proxy_buffering off` + 1 h read timeout, `Permissions-Policy: camera=(self)`. Builds use `network: host` (container DNS on this machine). **Kaspersky (kesl) on this machine hangs host->container TCP on common container ports (80, 8080, 8088 ...)**, so inside the containers the backend listens on 8081 and nginx on 8089; published ports are still 8080 and 8088. No BuildKit here (legacy builder, layer cache only). First build 7m47s, cached rebuild ~10 s. Verified through nginx: login, SSE open > 45 s with heartbeats and a live event, check-in with photo (201, photo 200), invite email in Mailpit, `Permissions-Policy` header. README walked through literally with a throwaway compose project and a fresh database (`-p vtcheck`, other infra ports): admin first login with the bootstrap password -> 403 `PASSWORD_CHANGE_REQUIRED` until the password is changed, demo guard/interviewers/rooms, check-in, SSE, photo, mail all work. Note: `docker compose --profile full down` also removes the postgres and mailpit containers (not the volumes); run `docker compose up -d` again for developer mode.
**Lessons:** Playwright `getByRole('listitem')` can see 0 items while a list refetches, so poll on the list text; axe run while a MUI dialog is still fading in reports a false contrast failure on its title (wait ~600 ms); an erased candidate's name becomes "Purged", so it stops matching a name search (search by ref); `vitest` under heavy CPU load (load avg 17) times out random tests, run with `--poolOptions.threads.minThreads=1 --poolOptions.threads.maxThreads=3`; audit rows get `occurred_at = now()` from the DB, so "has the scheduled run happened" is read from `details.ranAt` (the injected clock) not from `occurred_at`.

### 0.9 Final full run (session 8, 2026-12-15)
| Check | Result |
|---|---|
| `scripts/mvn.sh test` | **774 tests, 0 failures, 0 errors, 0 skipped** |
| Frontend `npx vitest run` | **244 tests / 25 files, all green** (under heavy CPU load a few unrelated tests time out; they pass alone, see lessons) |
| `npm run build` | green |
| e2e `module05` / `module05-extras` / `module05-restart` | 57 / 11 / 14 PASS, 0 FAIL |
| e2e `module07` / `module08` / `module09` / `module11` | 33 / 56 / 59 / 64 PASS, 0 FAIL (`module09` with -Xmx192m, its 50 000-row seed is deleted again) |
| e2e `modules-ui-backend` | 51 PASS |
| real Chrome `ui-smoke` / `ui-admin-dashboard` / `ui-reports` / `ui-privacy` / `ui-system-health` | 9 / 26 / 26 / 36 / 11 PASS (axe WCAG A/AA = 0 violations where checked, tablet + phone without sideways scroll) |
| Docker full profile | built and run; login, SSE through nginx (> 45 s), check-in + photo, email in Mailpit, Permissions-Policy verified |
First runs that failed and were fixed **in the script** (not weakened): `ui-system-health` (regex ignored the date in "Updated 15 Dec 00:10:11"), `module09` (picked the first "Zoë" row, which could be a leftover from an earlier run, now matches this run's candidate). A transient `Internal Server Error` seen on the dashboard was the Vite proxy while the backend was restarting (log: `ECONNREFUSED 127.0.0.1:8080`).

## 0.2 Lessons learned (keep in mind for later modules)
- Quartz job keys must be unique per due time (a job rescheduling itself under its own key gets deleted by Quartz at completion).
- Anything scheduled in Quartz inside a Spring tx only becomes visible at commit; `idleWaitTime` must be short.
- The shell has an unrelated `ADMIN_PASSWORD` env var: e2e scripts use `E2E_ADMIN_*` names. Admin password policy rejects passwords containing the email name ("admin").
- `scripts/e2e/*.mjs` print PASS/FAIL lines; run with backend started via `APP_TIME_SCALE=30 APP_RECONCILE_INTERVAL_MS=3000 APP_RECONCILE_GRACE_MS=1500 APP_BOOTSTRAP_SEED_DEMO=true` (`module05-restart.mjs` starts/kills its own backend; stop other backends on :8080 first). Never `pkill -f visitor-tracker.jar` (kills the calling shell); kill by PID.
- Demo accounts (seed-demo, DEV ONLY): guard@example.com, priya@example.com, rahul@example.com (password in `BootstrapRunner.java`); admin@example.com with the bootstrap password from `.env.example` (must change at first login; the e2e lib changes it, see `scripts/e2e/lib.mjs`). The repo is PUBLIC, so passwords are deliberately not written in the docs.

Specs are the source of truth: `requirement.md` and `modules/NN-*/spec.md`, plus `docs/api-reference.md`, `docs/database-schema.md`, `docs/architecture.md`, `docs/testing-strategy.md`.

---

## 1. Environment facts (this machine)

| Item | Fact |
|---|---|
| Java | Only a Java 21 **runtime** (no `javac`). Maven is not installed. |
| Build backend | Use `scripts/mvn.sh <args>` (runs `maven:3.9-eclipse-temurin-21` in Docker with `--network host`; container DNS does not work without host networking). Example: `scripts/mvn.sh -q -B -DskipTests package`. Maven cache: `~/.m2`. Dependencies are already downloaded. |
| Run backend (tip) | Stop it by PID (`ss -ltnp | grep 8080`), **not** `pkill -f visitor-tracker.jar` — that pattern also matches the calling shell and kills the tool call. |
| Run backend | After build: `java -jar backend/target/visitor-tracker.jar` (host Java 21 runtime is enough). If `ImageIO` fails in headless mode, run it in a `eclipse-temurin:21-jre` container with `--network host`. |
| Node | v20.20 / npm 10.8 available on host (frontend can be built locally). |
| Docker infra (already running) | `docker compose up -d` started **postgres** (host port **5434**; db/user/password from `.env.example`) and **mailpit** (SMTP 1025, web UI http://localhost:8025). Host ports 5432/5433 are used by other projects — do not touch them or the `neo4j` container. |
| GitHub | Private repo https://github.com/ArijitRoy-Coditas/interview-visitor-tracking-system (created in session 6 with `gh`, logged in as ArijitRoy-Coditas); `origin` = that repo, branch `main` tracks `origin/main`. Pushed up to the Module 08 commit; push later work only when the user asks. |
| Git | Session 2 ended with a second local commit containing all compiled backend code. Frontend does not exist yet. |

---

## 2. DONE so far (compiles; Module 05 paths verified end to end, others only as exercised by its e2e)

### Infrastructure / config
- `docker-compose.yml` (postgres, mailpit; `--profile full` adds `backend` + `frontend` services that reference `./backend` and `./frontend` Dockerfiles that **do not exist yet**).
- `.env.example`, `.gitignore`, `scripts/mvn.sh`.
- `backend/pom.xml` (Spring Boot 3.3.5, Java 21; web, security, jdbc, validation, quartz, mail, thymeleaf, actuator, spring-session-jdbc, flyway, commons-csv, poi-ooxml). **No JPA** — data access is `JdbcClient` (deviation from spec text, which said JPA/jOOQ).
- `backend/src/main/resources/application.yml` (all `app.*` properties incl. `app.time-scale`, a TEST-ONLY factor: `30` makes "1 minute" last 2 s).
- Flyway migrations: `V001__schema.sql` (all tables, audit append-only trigger), `V002__quartz.sql` (extracted from quartz-2.3.2 jar, DROPs removed), `V003__spring_session.sql`.
- `templates/email/generic.html` (Thymeleaf email layout).

### Java (package `com.coditas.visitortracker`, under `backend/src/main/java/...`)
| Package | Files written |
|---|---|
| (root) | `VisitorTrackerApplication` |
| `common` | `AppProperties`, `TimeScale`, `ClockConfig`, `Db` (OffsetDateTime helpers — pgjdbc cannot bind `Instant`, always use `Db.ts()`), `ApiException`, `GlobalExceptionHandler`, `RequestContext` (+filter), `RateLimiter`, `Texts`, `Hashing` |
| `common.events` | `InterviewEvent`, `AlertEvent`, `EmailFailedEvent` (published via `ApplicationEventPublisher`; listeners must be `@TransactionalEventListener(AFTER_COMMIT, fallbackExecution=true)`) |
| `user` | `Role`, `UserRow`, `UserRepository`, `UserTokenService`, `PasswordPolicy`, `UserAdminService`, `UserAdminController` (+ `/api/lookups/interviewers`) |
| `auth` | `AuthUser`, `CurrentUser`, `SecurityConfig` (cookie session, CSRF cookie `XSRF-TOKEN`, role rules), `SessionPolicyFilter` (12 h absolute + must-change-password gate), `SessionRevoker`, `AuthService` (lockout 5 tries/15 min, forgot/reset), `AuthController` |
| `settings` | `SettingKey`, `Settings`, `SettingsService`, `SettingsController` |
| `room` | `RoomController` (admin CRUD + `/api/lookups/rooms`) |
| `audit` | `Actor`, `AuditAction`, `AuditService`, `AuditController` (search + CSV export), `TimelineService` |
| `notification` | `EmailContent`, `EmailTemplateService`, `OutgoingEmail`, `SendResult`, `EmailSender`, `SmtpEmailSender`, `LoggingEmailSender`, `RetryPolicy`, `OutboxService`, `OutboxWorker`, `EmailAdminController` |
| `interview` | `InterviewStatus`, `Interview`, `InterviewRepository`, `InterviewStateMachine` (pure), `InterviewCommandService` (createCheckedIn, start, autoStart, extend, exit, forceExit, autoClose, setLeftFlag), `EndOfDayCloser` |
| `alert` | `OvertimeAlert`, `AckTokenService` (token = HMAC(secret, alertId); hash stored), `AlertNotifier` (all alert emails), `AlertService` (open, recordReminder, markExhausted, closeAlert, acknowledge, queries), **`AlertController`** (public `GET/POST /api/public/acks/{token}` with state + `{all:true}`; `POST /api/interviews/{id}/acknowledge`; `POST /api/admin/alerts/{id}/acknowledge`; `GET /api/interviews/{id}/alerts`) |
| `report` | `CsvSafe` only (formula-injection guard) |
| `timer` (Step 1) | `TimerService` (only class touching Quartz; groups `deadline`/`reminder`/`autostart`; AFTER_COMMIT listeners for `InterviewEvent`/`AlertEvent`, each `REQUIRES_NEW`), `TimerJob`, `handler/DeadlineHandler`, `handler/ReminderHandler`, `handler/AutoStartHandler`, `ReconcileService` (`@Scheduled` + on `ApplicationReadyEvent`; repairs overdue deadlines/reminders/auto-starts, re-creates missing triggers, audits `TIMER_RECONCILED`), `TimerController` (`GET /api/admin/system/timers`), `TimerHealthIndicator` |
| `interview` (Step 3) | + `InterviewAccess` (Guard only non-exited, Interviewer own, Admin all; else 404), `InterviewCard` record, `InterviewCardService` (`find/get/query(where, params, tail)` — one SQL join incl. current-cycle alert; `canExtend` + `extendBlockedReason`; purged -> "Purged"), `InterviewController` (get, timeline, start, extend, exit, left-flag, admin force-exit; role checks in controller) |
| `checkin`, `photo`, `privacy` (Step 4) | `CheckInRequest`, `CheckInService` (idempotent by `clientRequestId`, duplicate phone/email rule, room WARN/BLOCK, advisory lock per phone, photo stored first and deleted on failure, ID number AES-GCM encrypted + last4), `CheckInController` (`POST /api/guard/check-ins`, multipart `data`+`photo`, 201 -> `InterviewCard`), `PhotoService` (magic bytes, <=3 MB, header-size bomb guard, resize <=1024, re-encode JPEG), `ObjectStore`/`LocalObjectStore`, `PhotoController` (`GET /api/interviews/{id}/photo`, `no-store`), `privacy/FieldEncryptor` (fails at startup if key is not base64 32 bytes — covers that part of Step 9) |

---

## 3. Facts to remember about the early steps (all done)
- `TimerService` schedules from AFTER_COMMIT listeners inside `REQUIRES_NEW` transactions (Spring's `LocalDataSourceJobStore` only commits Quartz rows when a Spring tx is active).
- `InterviewCardService` SQL (aliases `i,c,r,u,a`); `CheckInService` advisory locks on phone and email; `@Valid @RequestPart("data")` JSON part in `CheckInController`.
- `terminated_at` is set to the **deadline** in `DeadlineHandler`; Quartz grace/reconcile use `app.reconcile-grace-ms`.
- ID proof type enum: `AADHAAR, PAN, PASSPORT, DRIVING_LICENCE, VOTER_ID, COMPANY_ID, OTHER`. Check-in request has the extra required field `noticeAcknowledged: true`.
- Original per-module plans for the steps (realtime, dashboards, reports, privacy, bootstrap) are superseded by the module specs and `docs/api-reference.md`.

## 4. Frontend
Done: login / forgot / set-password / change-password, Guard (dashboard + check-in with camera), Interviewer, public Ack page, Admin: dashboard, reports, users, rooms, settings, email log, audit log, privacy, system health. Shared: `useLiveEvents`, `useServerClock`, role-guarded router. Nothing left from the original list.

## 5. Finish — done in session 8
`docs/getting-started.md` and `README.md` rewritten and verified from a clean state (fresh compose project with its own database); "Deviations from spec" lives in `docs/getting-started.md`.

## 6. Design contracts to keep consistent

- All state changes: lock interview row (`InterviewRepository.lock`) **first**, alert second (same order everywhere) to avoid deadlocks.
- Every write that matters calls `AuditService` in the same transaction; events are published inside the transaction and acted on after commit.
- Emails are only queued through `OutboxService.enqueue(type, idempotencyKey, to, cc, interviewId, alertId, EmailContent)`; keys already used: `alert:{id}:initial|reminder:{n}|escalation|exhausted|admin-initial`, `iv:{id}:terminated|terminated-admin`, `fallback:{emailId}`, `invite:*`, `reset:*`.
- Time: store UTC `timestamptz`; deadlines use `TimeScale` (`scale.minutes(..)`, `scale.seconds(..)`); never `Instant.now()` — inject `Clock`.
- Roles: GUARD = check-in/extend/exit; INTERVIEWER = own data + acknowledge; ADMIN = read everything + users/rooms/settings/reports/audit/privacy + ack-on-behalf + force-exit.
- Defaults and ranges of settings live in `SettingKey`; `max_extensions=0` ⇒ first deadline terminates directly.

## 7. What is genuinely still open
- **Push to GitHub:** `gh` is not logged in. Run `gh auth login`, then `gh repo create interview-visitor-tracking-system --private --source=. --remote=origin --push` (an `origin` may already exist from session 6; then just `git push`).
- Never verified against the real thing: S3 adapter against real AWS/MinIO; CSV opened in Excel itself; Gmail/Outlook rendering of the emails; real tablet/phone camera; HTTPS/HSTS deployment (nginx here is plain HTTP; `COOKIE_SECURE` must be true behind TLS).
- Not built (specs' later phases / gaps): Testcontainers/GreenMail (DB tests use the dev Postgres), 100-deadlines load test and kill-JVM-in-transaction chaos test, multi-instance SSE `LISTEN/NOTIFY`, 30/min check-in rate limit, optimistic `STALE_VERSION`, key-rotation background task, legal hold, SSO/2FA, virtualised guard list, PWA manifest, OWASP ZAP/dependency scan in CI, PIA and go-live checklist items (non-dev).
- Test-only settings to keep at defaults in production: `APP_TIME_SCALE=1`, `APP_BOOTSTRAP_SEED_DEMO=false`, new `APP_ENCRYPTION_KEY` and `APP_ACK_TOKEN_SECRET`.
- The e2e scripts leave demo data in the dev DB ("E2E.../UI..." candidates, extra users/rooms); harmless.
