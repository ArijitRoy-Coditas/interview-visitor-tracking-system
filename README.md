# Interview Visitor Tracking System

A web app that tracks every interview candidate from **gate entry to gate exit**. A guard registers the candidate (live photo, interviewer, room, allotted time); the **server** keeps the deadline, emails the interviewer an **Acknowledge** link when time runs over (reminders, escalation to Admin/HR), allows at most two 15-minute extensions after acknowledgement, terminates the interview after the last one, and writes everything to an append-only audit log. Admin/HR get dashboards, reports with CSV/Excel export, user/room/settings management, privacy tools and a system-health screen.

Stack: Java 21 + Spring Boot 3 (JdbcClient, Quartz, Flyway), PostgreSQL 16, React + TypeScript + MUI + Vite, SSE for live updates, Mailpit as the fake mail server in development.

> All eleven modules are built. Specs: [`requirement.md`](requirement.md), [`modules/`](modules/), [`docs/`](docs/). Where the build differs from the specs see [Deviations from spec](docs/getting-started.md#deviations-from-the-spec). Status and history: [`progress.md`](progress.md).

## Prerequisites

| For | You need |
|---|---|
| Quick start (everything in Docker) | Docker with Compose v2 (`docker compose`), free ports **8088, 8080, 5434, 1025, 8025** |
| Developer mode | the above for Postgres/Mailpit, plus Java 21 **runtime** (`java -version`), Node 20+ / npm 10+. Maven is **not** needed on the host: `scripts/mvn.sh` runs it in a container |
| Running the browser e2e scripts | Google Chrome at `/usr/bin/google-chrome` (or edit the script) |

## Quick start (full stack in Docker)

```bash
git clone <this repo> && cd interview-visitor-tracking-system
docker compose --profile full up --build -d      # first build downloads Maven/npm dependencies: several minutes
```

| What | URL |
|---|---|
| **The app** (nginx: web UI + `/api` proxy, SSE unbuffered) | http://localhost:8088 |
| Backend directly | http://localhost:8080 (health: `/actuator/health`) |
| **Mailpit** (every email the system sends lands here) | http://localhost:8025 |
| PostgreSQL | `localhost:5434` (database, user and password: `DB_NAME`, `DB_USER`, `DB_PASSWORD` in [`.env.example`](.env.example)) |

**Where to get the credentials.** None are printed here on purpose.
* **Admin:** the first start creates one Admin from `BOOTSTRAP_ADMIN_EMAIL` and `BOOTSTRAP_ADMIN_PASSWORD`. Copy [`.env.example`](.env.example) to `.env` (never commit it) **and set your own password there before the first start**, then log in with that email and password. The app makes you choose a new password at first login (10+ characters, must not contain the part of your email before the `@`). If you do not create a `.env`, the defaults listed in `.env.example` apply; they are for local development only.
* **Guard and Interviewers:** log in as Admin, open **Users**, create them, and read the invite email in Mailpit (http://localhost:8025): its link lets the new user choose a password. This is how real accounts are created.
* **Demo accounts (DEV ONLY):** with `SEED_DEMO=true` (the compose default, set it to `false` for anything real) the first start also creates a demo guard, two demo interviewers and rooms 1A, 1B, 2A, 3B, so the screens have something to show. Their e-mail addresses and the demo password are defined in [`BootstrapRunner.java`](backend/src/main/java/com/coditas/visitortracker/bootstrap/BootstrapRunner.java).

Stop with `docker compose --profile full down` (add `-v` only if you want to delete the database and photos).

## Developer mode (only infrastructure in Docker)

```bash
docker compose up -d                                   # PostgreSQL :5434 + Mailpit :1025/:8025 only
scripts/mvn.sh -q -B -DskipTests package               # builds backend/target/visitor-tracker.jar
APP_BOOTSTRAP_SEED_DEMO=true java -jar backend/target/visitor-tracker.jar   # run from the repository root (photos go to ./.data/photos)
cd frontend && npm install && npm run dev              # http://localhost:5173, proxies /api and /actuator to :8080
```
Open http://localhost:5173. Use `http://localhost` for camera tests: browsers only allow the camera on localhost or HTTPS. `scripts/restart-backend.sh [logfile]` restarts the backend (kills the old one by PID, waits until healthy).

## Looking at things

* **Emails:** http://localhost:8025. Overtime alerts, reminders, escalations, "must leave" notices, invites and password resets all arrive there. The Admin "Email log" screen shows the same mails with every attempt, and can re-send.
* **What each role sees**
  * *Guard* - "Inside now" (cards sorted by urgency, countdown, Extend / Mark exit) and "New check-in" (camera or file upload).
  * *Interviewer* - "My candidates": pending acknowledgements, today, history; Acknowledge / Start / "candidate already left".
  * *Admin* - Dashboard (KPI tiles, filterable table, needs-review, detail drawer), Reports (+ CSV/Excel), Users, Rooms, Settings, Email log, Audit log, Privacy (retention status, dry run, erase a candidate, audited ID-number reveal), System health.
* **Trigger an overtime alert quickly.** The minimum allotted time is 5 minutes, so use the TEST-ONLY time scale: with `APP_TIME_SCALE=30` every "minute" lasts 2 s (a 5-minute interview is overtime after 10 s; reminders come every 2 s). Developer mode:
  ```bash
  APP_TIME_SCALE=30 APP_RECONCILE_INTERVAL_MS=3000 APP_RECONCILE_GRACE_MS=1500 APP_BOOTSTRAP_SEED_DEMO=true java -jar backend/target/visitor-tracker.jar
  ```
  Docker: put the same three variables in a `.env` file next to `docker-compose.yml` (copy `.env.example`) and run `docker compose --profile full up -d`. Then check in a candidate as the Guard with 5 minutes, watch the card turn amber, open Mailpit, click **Acknowledge**, and press **Extend** as the Guard. Never set a time scale other than 1 in a real environment.

## Running the tests

| What | Command | Notes |
|---|---|---|
| Backend (unit + DB-backed integration) | `scripts/mvn.sh test` | DB-backed tests use the database `visitor_tracker_test` on the dev PostgreSQL (:5434, created on demand) and are **skipped**, not failed, when it is unreachable. The S3 compatibility test needs `S3_TEST_ENDPOINT` and is skipped otherwise |
| Frontend | `cd frontend && npx vitest run && npm run build` | |
| End-to-end scripts | `node scripts/e2e/<script>.mjs` | against the **running** stack, see below |

**E2E prerequisites.** Docker infra running; for the browser scripts install both libraries in the project root with **one** command (installing them separately prunes the first): `npm i --no-save playwright-core axe-core`. Browser scripts need `npx vite` on :5173 (in `frontend/`) and Chrome.
**Login rate limit:** logins are limited to 20 per 10 minutes per IP, so after a couple of runs the scripts fail with `429`. Restart the backend between runs (`scripts/restart-backend.sh`).
The scripts leave demo data (extra candidates, "E2E..." rooms/users) in the dev database; that is harmless.

| Script | Backend must be started with |
|---|---|
| `module05.mjs`, `module05-extras.mjs`, `module07.mjs`, `ui-admin-dashboard.mjs` | `APP_TIME_SCALE=30 APP_RECONCILE_INTERVAL_MS=3000 APP_RECONCILE_GRACE_MS=1500 APP_BOOTSTRAP_SEED_DEMO=true` |
| `module05-restart.mjs` | starts and kills its own backend - stop others on :8080 first |
| `module08.mjs`, `modules-ui-backend.mjs`, `ui-smoke.mjs` (run `clear-inside.mjs` first), `ui-reports.mjs`, `ui-privacy.mjs` | `APP_BOOTSTRAP_SEED_DEMO=true` |
| `module09.mjs` | `APP_BOOTSTRAP_SEED_DEMO=true` and `java -Xmx192m` (proves the export streams); needs `docker exec` access to the postgres container |
| `module11.mjs` | `APP_BOOTSTRAP_SEED_DEMO=true`, started from the repo root with output to a file, then `E2E_BACKEND_LOG=<that file> node scripts/e2e/module11.mjs` (also scans the log for personal data) |

## Configuration

Technical settings come from environment variables (`application.yml` maps them to `app.*`). Business settings (interview minutes, extensions, reminders, retention, time zone, ...) are edited by the Admin on the **Settings** screen and stored in the database.

| Environment variable | `app.*` / meaning | Default |
|---|---|---|
| `DB_URL`, `DB_USER`, `DB_PASSWORD` | PostgreSQL connection | local dev values in [`.env.example`](.env.example) / `application.yml` |
| `MAIL_HOST`, `MAIL_PORT` | SMTP server | `localhost`, `1025` (Mailpit) |
| `APP_MAIL_ENABLED`, `APP_MAIL_FROM` | send mail / sender address | `true`, `alerts@visitor-tracker.local` |
| `APP_BASE_URL` | base of links in emails (acknowledge, invite) | `http://localhost:5173` (compose: `:8088`) |
| `APP_ENCRYPTION_KEY` | base64 of 32 bytes; AES-256-GCM key for ID numbers (`openssl rand -base64 32`). The app refuses to start with a bad key. **Change it for any real environment and keep it: data encrypted with a lost key is unreadable** | a dev-only key |
| `APP_ACK_TOKEN_SECRET` | secret behind acknowledge-link tokens. Change it for real use | dev-only value |
| `APP_BOOTSTRAP_ADMIN_EMAIL`, `APP_BOOTSTRAP_ADMIN_PASSWORD` | first Admin, created only when there are no users; must change the password at first login. **Set your own** (compose reads them from `.env` as `BOOTSTRAP_ADMIN_EMAIL` / `BOOTSTRAP_ADMIN_PASSWORD`) | dev defaults in `.env.example` |
| `APP_BOOTSTRAP_SEED_DEMO` | **DEV ONLY**: demo guard, interviewers, rooms | `false` (compose: `true`) |
| `APP_STORAGE_TYPE` | `local` (disk) or `s3` | `local` |
| `APP_PHOTO_DIR` | photo directory for `local` | `.data/photos` (compose: `/data/photos` volume) |
| `APP_S3_BUCKET`, `APP_S3_REGION`, `APP_S3_ENDPOINT`, `APP_S3_PATH_STYLE`, `APP_S3_ACCESS_KEY`, `APP_S3_SECRET_KEY` | S3 storage (AWS, MinIO, any S3-compatible store). Keep the bucket private; objects are written with SSE-S3. Empty keys = default AWS credentials chain; `APP_S3_ENDPOINT` + `APP_S3_PATH_STYLE=true` for MinIO | - |
| `COOKIE_SECURE` | set `true` behind HTTPS (required for any real deployment; the camera also needs HTTPS) | `false` |
| `APP_TIME_SCALE` | **TEST ONLY**, `30` = a minute lasts 2 s | `1` |
| `APP_RECONCILE_INTERVAL_MS`, `APP_RECONCILE_GRACE_MS`, `APP_OUTBOX_POLL_MS` | safety-net loop / grace / email poll | `30000`, `10000`, `2000` |

Switching to S3 example: `APP_STORAGE_TYPE=s3 APP_S3_BUCKET=visitor-photos APP_S3_REGION=ap-south-1 java -jar ...`. The S3 adapter is tested against a mock and an S3-compatible mock server, not against real AWS or MinIO.

## Project layout

```
backend/                 Spring Boot app (com.coditas.visitortracker: auth, user, settings, room, checkin, photo, interview,
                         timer, alert, notification, realtime, dashboard, report, audit, privacy, bootstrap, common)
  src/main/resources/db/migration   Flyway: schema, Quartz, Spring Session
frontend/                React + Vite app (src/pages/{guard,interviewer,admin}, src/live = SSE hooks)
scripts/mvn.sh           Maven in Docker (no local Maven)        scripts/restart-backend.sh   dev helper
scripts/e2e/             end-to-end scripts against the real stack
backend/Dockerfile, frontend/Dockerfile (+ nginx.conf.template)   images for the `full` profile
docker-compose.yml       postgres + mailpit; `--profile full` adds backend + frontend images
modules/, docs/, requirement.md, progress.md    specs, API reference, DB schema, status
```

## Troubleshooting

| Symptom | Cause / fix |
|---|---|
| `port is already allocated` / `address already in use` on **5434, 8025, 8080, 5173, 8088** | another process owns it. Find it with `ss -ltnp \| grep -E ':8080\|:5173\|:5434\|:8025\|:8088'`. Stop your own old backend by PID (`kill <pid>`). Do **not** use `pkill -f visitor-tracker.jar` in a shell script that contains that text: it kills itself. Change compose ports with `DB_PORT`, `MAILPIT_UI_PORT`, `MAILPIT_SMTP_PORT` in `.env` |
| Backend fails at startup with `app.encryption-key must be a base64 encoded 32-byte key` | set `APP_ENCRYPTION_KEY` to `openssl rand -base64 32` |
| Photo upload fails with an `ImageIO`/headless error | start Java with `-Djava.awt.headless=true`; if the host JRE still lacks image libraries run the jar in an `eclipse-temurin:21-jre` container with `--network host` (the Docker image already does this) |
| `429 Too many requests` on login | login rate limit (20 / 10 min / IP); wait, or restart the backend |
| Admin cannot log in with the password from `.env` | the first password was already changed at first login (the database remembers it). Use "Forgot password" and read the mail in Mailpit, or reset the database volume (`docker compose down -v`, **deletes all data**) |
| Camera does not start | use `http://localhost` or HTTPS; allow the camera in the browser; otherwise the form offers a file upload |
| No emails arrive | check Mailpit (:8025) and the Admin "Email log" for FAILED rows; `MAIL_HOST`/`MAIL_PORT` must point to the SMTP server (`mailpit:1025` inside compose) |
| `curl localhost:8080` / `:8088` hangs although the containers are healthy | a host security product (seen: Kaspersky `kesl`) intercepting host-to-container traffic on common ports. The compose file already runs the containers on internal ports 8081 (backend) and 8089 (nginx) and publishes them as 8080 / 8088, which avoids it here; if it still hangs, change the published port numbers |
| Docker build cannot download dependencies ("Temporary failure in name resolution") | on some hosts container DNS only works with host networking; the compose file already builds with `network: host`. For `scripts/mvn.sh` the same flag is built in |
| DB tests are reported as skipped | PostgreSQL on :5434 is not running (`docker compose up -d`) |
