# Getting Started

> **Status: nothing to run yet.** This repository currently contains only the plan and specifications. There is no backend, frontend, database or Docker setup. This page describes **how the system will be started once Phase 0 is built** (see [build plan](build-plan.md)), so the team knows the target. Commands below are planned, not working.

## 1. Is the database connected?

**No.** No application code exists, so there is no database, no connection, and no migrations yet.

What exists is the **design**: PostgreSQL 16, tables and constraints in [database-schema.md](database-schema.md). The database will be connected during **Phase 0 / Module 01**:

1. PostgreSQL runs as a container (Docker Compose).
2. The Spring Boot app reads the connection from environment variables (`DB_URL`, `DB_USER`, `DB_PASSWORD`).
3. **Flyway** creates the tables automatically on first start (including the Quartz and session tables).
4. `/actuator/health` reports the database as `UP` or `DOWN`, which is how you will check the connection.

## 2. Planned startup (after Phase 0)

### Prerequisites
- Java 21, Maven 3.9+
- Node 20+ and npm
- Docker and Docker Compose
- A browser; use `http://localhost` for camera testing (browsers allow the camera on localhost only; any other address needs HTTPS)

### Planned repository layout
```
backend/            Spring Boot app
frontend/           React + Vite app
docker-compose.yml  postgres, minio, mailpit
.env.example        template for local settings (copy to .env)
```

### Planned steps
```bash
# 1. Local settings (never commit .env)
cp .env.example .env

# 2. Start infrastructure: PostgreSQL, MinIO (photos), Mailpit (fake email inbox)
docker compose up -d

# 3. Start the backend (runs Flyway migrations, seeds a first Admin and sample rooms)
cd backend && ./mvnw spring-boot:run

# 4. Start the frontend
cd frontend && npm install && npm run dev
```

### Planned local addresses
| What | URL |
|------|-----|
| App (React) | http://localhost:5173 |
| API | http://localhost:8080/api |
| Health check | http://localhost:8080/actuator/health |
| Mailpit (see alert emails locally) | http://localhost:8025 |
| MinIO console (photos) | http://localhost:9001 |

### First login (planned)
The first start creates one Admin from `.env` (`BOOTSTRAP_ADMIN_EMAIL`, `BOOTSTRAP_ADMIN_PASSWORD`), which must be changed at first login. The Admin then creates guards and interviewers.

## 3. What to do right now

1. Review and confirm the assumptions in [requirement.md](../requirement.md#3-clarifying-questions-and-assumed-answers).
2. Decide hosting, email provider and retention period (see [build plan, section 5](build-plan.md#5-decisions-needed-from-you-before-coding)).
3. Start **Phase 0** (project skeleton, Docker Compose, CI). Once it exists, this page will be updated with real, tested commands.
