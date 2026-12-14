# Architecture

## 1. Big picture

```mermaid
flowchart LR
  subgraph Browser["Browsers (React SPA)"]
    G[Guard desk<br/>tablet / PC]
    I[Interviewer<br/>phone / PC]
    A[Admin / HR]
  end
  Mail[(Interviewer's inbox)]

  subgraph Server["Spring Boot application (one deployable)"]
    API[REST API + Security]
    SSE[SSE hub]
    LIFE[Lifecycle service<br/>state machine]
    TIM[Quartz scheduler<br/>+ reconcile job]
    OUT[Email outbox worker]
    PUR[Retention purge job]
  end

  DB[(PostgreSQL<br/>data + Quartz tables)]
  OBJ[(S3 / MinIO<br/>photos)]
  SMTP[[SMTP / SES]]

  G & I & A -- HTTPS --> API
  API --> SSE -- live events --> G & I & A
  API --> LIFE --> DB
  LIFE --> TIM --> DB
  TIM --> LIFE
  LIFE --> OUT --> SMTP --> Mail
  OUT --> DB
  API --> OBJ
  PUR --> DB & OBJ
  Mail -- "Acknowledge link" --> API
```

**Key idea:** the **database row is the source of truth** for every deadline (`interviews.deadline_at`, `overtime_alerts.next_reminder_at`). The scheduler is only an *alarm clock* that wakes the code up on time. If an alarm is lost, a reconciliation job finds the overdue row and does the work anyway.

## 2. Style: modular monolith

One Spring Boot app with clean packages (one per module). It is simpler to run and test than microservices, and the load (tens of candidates at once) does not need more. Modules talk through Java interfaces and domain events, so a module can be split out later.

```
com.company.visitortracker
 ├─ common      (Clock, errors, ids, security helpers)
 ├─ auth        (login, sessions, RBAC)         → Module 01
 ├─ user                                          → Module 01
 ├─ settings, room                                → Module 02
 ├─ checkin, photo                                → Module 03
 ├─ interview   (state machine, extend, exit)     → Module 04
 ├─ timer       (Quartz jobs, reconcile, alerts)  → Module 05
 ├─ notification (outbox, templates, senders)     → Module 06
 ├─ realtime    (SSE hub)                         → Module 07
 ├─ dashboard   (read models)                     → Module 08
 ├─ report      (queries, CSV/XLSX)               → Module 09
 ├─ audit                                         → Module 10
 └─ privacy     (retention purge, encryption)     → Module 11
```

## 3. Why Quartz (the scheduler recommendation)

| Option | Survives restart? | Works with several app instances? | Extra infrastructure | Verdict |
|--------|-------------------|-----------------------------------|----------------------|---------|
| Spring `@Scheduled` | **No** — jobs live in memory. We would have to build our own "what is due?" polling. | Runs on every instance (double firing) unless we add locking | None | Fine for housekeeping, **not** for per-interview timers |
| **Quartz with JDBC store** | **Yes** — triggers are rows in PostgreSQL | **Yes** — clustered mode, each trigger fires once | **None** (same DB) | **Recommended** |
| Redis delay queue | Only if Redis persistence is configured correctly | Yes | **Adds Redis** and a second place where state can disagree with the database | Overkill for ~50 timers |

Reasons in plain words:
- A timer must survive a restart or crash → Quartz stores it in the database we already have.
- We want **no extra servers** to run or monitor.
- Quartz has built-in **misfire handling** (what to do if the server was down when a timer was due) and **clustering**.
- We still do **not** trust it blindly: a **reconcile job** (every 30 s and on startup) re-checks the database. Handlers are **idempotent**, so a double fire is harmless.

Details: [Module 05](../modules/05-timer-and-alerts/spec.md).

## 4. Other decisions

| Topic | Decision | Reason |
|-------|----------|--------|
| Auth | Session cookie (HttpOnly, Secure, SameSite=Lax) + CSRF token; Spring Session JDBC | `EventSource` (SSE) cannot send an `Authorization` header but does send cookies. Sessions can be revoked instantly (deactivated guard). |
| Real time | SSE, not WebSocket | We only push server → browser. SSE is simpler, auto-reconnects, passes proxies easily. Browser actions use normal REST. |
| Countdown display | Browser renders a countdown from `deadline_at` and a server-time offset | The server remains the authority; the browser clock is cosmetic. |
| Email reliability | Transactional **outbox** table + worker with retry/backoff | An email is never lost if SMTP is down or the app restarts. Doubles as the email log. |
| Concurrency | Row lock (`SELECT … FOR UPDATE`) on the interview inside each transition | Guard clicks Extend while the timer fires → they run one after the other, never together. |
| Time | `java.time.Clock` injected everywhere; stored as `timestamptz` (UTC) | Testable timers; no timezone bugs |
| IDs | UUID primary keys; human-friendly `public_ref` like `IV-20261214-0007` | Safe in URLs, readable on screen |
| Migrations | Flyway, including Quartz tables | Repeatable environments |
| Photos | Private S3-compatible bucket; app returns short-lived signed URLs only to authorised roles | No public image links |
| Config | 12-factor env variables; secrets from a secret store | |
| Observability | Structured JSON logs, Micrometer metrics, `/actuator/health`, alert on "overdue alerts not fired" and "outbox FAILED > 0" | |

## 5. Deployment (MVP)

- `docker-compose`: `app`, `postgres`, `minio`, `reverse-proxy` (TLS), and in dev `mailpit` (fake SMTP).
- **HTTPS is mandatory**: browsers block camera access (`getUserMedia`) on plain HTTP except localhost.
- Daily encrypted DB backup; photo bucket versioning off (privacy) but lifecycle rule as backup for retention.
- Single app instance in MVP; Quartz clustering + DB-based SSE fan-out (LISTEN/NOTIFY) make a second instance possible without redesign.

## 6. Sizing sanity check

~200 check-ins/day × maybe 4 emails each = under 1,000 emails/day; ~50 live timers; a handful of SSE connections. One small VM (2 vCPU / 4 GB) is enough. The design cost goes into **correctness**, not scale.
