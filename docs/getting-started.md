# Getting Started

The system is built and runs. **The main instructions are in the [README](../README.md)** (quick start with Docker, developer mode, tests, configuration, troubleshooting). This page adds the details a developer needs.

## Is the database connected?
Yes. PostgreSQL 16 runs as a compose service (host port 5434). The backend reads `DB_URL`, `DB_USER`, `DB_PASSWORD`, **Flyway** creates every table on first start (schema, Quartz, Spring Session), and `GET /actuator/health` reports the database as `UP`/`DOWN` (details for the Admin).

## Commands that work
```bash
docker compose up -d                                  # PostgreSQL + Mailpit
scripts/mvn.sh -q -B -DskipTests package              # backend jar (Maven runs in Docker)
APP_BOOTSTRAP_SEED_DEMO=true java -jar backend/target/visitor-tracker.jar
cd frontend && npm install && npm run dev             # http://localhost:5173
docker compose --profile full up --build -d           # everything in containers: http://localhost:8088
```
| What | URL |
|---|---|
| App (dev server) / app (Docker, nginx) | http://localhost:5173 / http://localhost:8088 |
| API, health | http://localhost:8080/api, http://localhost:8080/actuator/health |
| Mailpit (alert emails) | http://localhost:8025 |

First login: the first start creates one Admin from `APP_BOOTSTRAP_ADMIN_EMAIL` / `APP_BOOTSTRAP_ADMIN_PASSWORD` (set them in your `.env`, see `.env.example`); the password must be changed at first login. With `APP_BOOTSTRAP_SEED_DEMO=true` (dev only) a demo guard and two interviewers are also created, see the README ("Where to get the credentials").

## Deviations from the spec
These are conscious differences between the build and the original module specs:

| Spec says | Build does | Why / note |
|---|---|---|
| JPA / jOOQ | Spring **JdbcClient** with plain SQL (parameterised) | simpler, explicit locking order; no ORM state |
| Reconcile, end-of-day close and retention as Quartz cron jobs | Spring `@Scheduled` loops: reconcile (30 s and on startup), `EndOfDayCloser` (state-based: closes everything checked in before the last 23:30 boundary), `RetentionJob` (state-based nightly 02:00 in the company zone, catches up after downtime) | the company time zone is a database setting a fixed cron cannot follow; state-based jobs survive restarts. Per-interview deadlines/reminders/auto-start **do** use Quartz (JDBC store) |
| Photos in S3/MinIO | Local-disk object store by default; an **S3 adapter** (`APP_STORAGE_TYPE=s3`) is built | verified against mocks only, not real AWS/MinIO. Object key is `photos/{uuid}.jpg` |
| - | `app.time-scale` / `APP_TIME_SCALE` | TEST-ONLY hook so e2e tests finish quickly; keep `1` |
| End-of-day close as a cron | State-based `EndOfDayCloser` | see above |
| Photo access via short-lived signed URLs | Session-bound, `no-store` endpoint `GET /api/interviews/{id}/photo` | the spec allows "the app's authorised endpoint" |
| Endpoint names `/api/guard/dashboard`, `/api/interviewer/dashboard`, `/history` | `/api/guard/interviews`, `/api/interviewer/interviews?scope=active\|history` | see [api-reference](api-reference.md) |
| - | Extra endpoints: `GET /api/admin/reports/by-position`, `GET /api/admin/privacy/candidates?q=` | needed by the Reports and Privacy screens |
| Check-in JSON | extra required field `noticeAcknowledged: true` | the guard confirms the privacy notice (FR-PR-9) |
| 30/min check-in rate limit, optimistic `STALE_VERSION` on extend | not built | extend is made safe by `expectedExtensionsUsed` |

For the open items and the history of decisions see [progress.md](../progress.md).
