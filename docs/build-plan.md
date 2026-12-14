# Build Plan — Phases and Estimates

Estimates are **rough, in person-days (pd)**, taken from each module spec. Assumed team: **1 backend (Java), 1 frontend (React), ~0.5 QA, ~0.25 DevOps**. Estimates include unit/integration tests and code review, not stakeholder waiting time. Treat them as ±25 %.

## 1. Order of work (module by module)

```mermaid
flowchart LR
  P0[Phase 0<br/>Foundation] --> M01[01 Auth & users]
  M01 --> M02[02 Settings & rooms]
  M01 --> M10a[10 Audit recording]
  M10a --> M06[06 Email outbox]
  M02 --> M04[04 Lifecycle]
  M10a --> M04
  M04 --> M03[03 Check-in]
  M04 --> M05[05 Timers & alerts]
  M06 --> M05
  M05 --> M07[07 Real-time]
  M07 --> M08a[08 Guard + Interviewer dashboards]
  M08a --> MVP((MVP<br/>pilot at the gate))
  MVP --> M08b[08 Admin dashboard]
  MVP --> M09[09 Reports & export]
  MVP --> M10b[10 Audit viewer]
  MVP --> M11[11 Retention & erasure]
  M08b & M09 & M10b & M11 --> P3[Phase 3 improvements]
```

## 2. Phases

### Phase 0 — Foundation (≈ 6 pd, week 1)
- Repo layout (backend Maven module, frontend Vite app), Docker Compose (Postgres, MinIO, Mailpit), CI pipeline (build, tests, lint, dependency scan, secret scan).
- Flyway baseline, Quartz + Spring Session tables, `Clock` bean, error model, logging (JSON, no PII), `@Personal` annotation, OpenAPI generation.
- Skeleton React app, API client with CSRF, MUI theme, role-based router shell.
- **Exit criteria:** "hello" endpoint + page deployed to a test environment through CI.

### Phase 1 — MVP: the core loop works end to end (≈ 95 pd, weeks 2–12)

| Order | Module | Scope in MVP | pd |
|---|---|---|---|
| 1 | 01 Auth & users | login, RBAC, lockout, invite/reset, basic user admin | 8 |
| 2 | 02 Settings & rooms | all settings + rooms CRUD | 4.5 |
| 3 | 10 Audit (recording core) | `AuditService`, append-only protection | 2 |
| 4 | 06 Email | outbox, SMTP sender, retry, log tables, templates | 11 |
| 5 | 04 Lifecycle | full state machine, extend, exit, force-exit, EOD close | 11 |
| 6 | 03 Check-in | camera, form, photo storage, idempotency | 11 |
| 7 | 05 Timers & alerts | Quartz, deadline/reminder/escalation, ack link, reconcile | 17 |
| 8 | 07 Real-time | SSE hub, role filtering, resync | 6.5 |
| 9 | 08 Dashboards (Guard + Interviewer, basic Admin list) | live lists, extend/exit, terminated banner, ack widgets | 13 |
| 10 | 11 Security foundations | TLS config, column encryption, private bucket, log-scrub test | 3 |
| — | Hardening, UAT with real guards, deployment, runbook | | 8 |
| | **Phase 1 total** | | **≈ 95** |

**Calendar:** ≈ 11 weeks for 2 developers (backend-heavy early, frontend-heavy later; modules 01–02 and the React shell run in parallel).

**MVP exit criteria**
1. A guard can check in a candidate with a photo on a tablet.
2. With no browser open, the interviewer receives the alert, reminders and escalation as specified.
3. Acknowledge → Extend (max 2) → Terminated → Exit works, every step audited.
4. Restart-mid-timer test passes.
5. Role isolation tests pass (guard/interviewer/admin).
6. Pilot with one gate for 1 week, no lost alerts.

> **Retention caveat:** the automated purge (Phase 2) must be live before real candidate data is kept for more than a few weeks. If the pilot is long, pull the purge job forward.

### Phase 2 — Admin, reporting, compliance (≈ 43 pd, ~4–5 weeks)

| Item | pd |
|---|---|
| 08 Admin dashboard: KPI tiles, filters, drawer, needs-review | 10 |
| 09 Reports and CSV/XLSX export | 11 |
| 10 Audit viewer, timeline UI, export | 5.5 |
| 11 Retention purge job, erasure, orphan sweeper, admin UI | 11.5 |
| 04 "Candidate already left" flag (FR-LC-8) | 2 |
| Privacy Impact Assessment support, pen-test fixes | 3 |
| **Total** | **≈ 43** |

### Phase 3 — Improvements (≈ 32 pd, optional, prioritise after pilot feedback)

| Idea | pd |
|---|---|
| Amazon SES / SendGrid adapter + bounce/complaint webhook | 4 |
| SSO (Google Workspace / Azure AD), optional MFA for Admin | 5 |
| Second app instance: SSE fan-out via LISTEN/NOTIFY, load test | 4 |
| Audit log hash-chain tamper evidence + nightly verification | 3 |
| Repeat-candidate lookup and HR **pre-registration** list for faster check-in | 8 |
| Async export for large ranges | 3 |
| SMS/WhatsApp channel for alerts (interface already exists) | 5 |

## 3. Summary

| Scope | pd | Calendar (2 dev + part-time QA) |
|---|---|---|
| Phase 0 | 6 | 1 week |
| Phase 1 MVP | 95 | ~11 weeks |
| Phase 2 | 43 | ~4–5 weeks |
| **Usable full product (0–2)** | **≈ 144** | **≈ 16–17 weeks** |
| Phase 3 (optional) | 32 | ~3 weeks |

If a faster first pilot is needed: ship Phase 1 minus the Admin list and move SSE to the 15-second polling fallback → saves ≈ 8 pd, but SSE is a stated requirement, so this is only a contingency.

## 4. Risks and mitigations

| Risk | Likelihood | Impact | Mitigation |
|---|---|---|---|
| Camera behaves differently on iOS Safari / old Android tablets | Medium | High (can't check in) | Test real devices in Phase 1 week 3; file-input fallback |
| Alert emails land in spam / are delayed by company mail filters | Medium | High | SPF/DKIM/DMARC, allow-list, guard-phone fallback, measure delivery in pilot |
| Timer correctness bugs (duplicates, misses) | Medium | High | Idempotent handlers, reconcile job, simulated-clock tests, restart tests, 100-timer load test |
| Corporate proxy breaks SSE | Low–Med | Medium | Heartbeat, polling fallback, test through the real proxy early |
| Retention/legal wording delayed | Medium | Medium | Start with Legal in week 1; configurable settings |
| Requirement ambiguity (assumptions Q1–Q17) | High | Medium | Confirm assumptions before Phase 1 coding of 04/05 (Q3, Q4, Q6, Q7) |
| Shared-desk security (left logged in) | Medium | Medium | Idle timeout, kiosk mode, training |
| Single instance = single point of failure | Medium | Medium | Health checks, auto-restart, reconcile on boot; Phase 3 second instance |

## 5. Decisions needed from you before coding

1. Confirm or change the assumptions in `requirement.md` — especially **Q3** (extension counted from click), **Q4** (reminder/escalation numbers), **Q6/Q7** (no extend without ack; terminate without ack).
2. Email provider and sender address (and who sets SPF/DKIM).
3. Hosting target (company server vs cloud) and object storage choice.
4. Retention period and notice wording (Legal).
5. Whether the email link should acknowledge on **open** (true one-click, scanner risk) or on a **button tap** (recommended).
