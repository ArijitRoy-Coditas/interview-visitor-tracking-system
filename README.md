# Interview Visitor Tracking System

Plan and specifications for a web app that tracks every interview candidate from **gate entry to gate exit**, with server-side timers, overtime email alerts, limited time extensions and a full audit trail.

> **Status:** planning only. No application code yet. Read in the order below.

## Reading order

1. [`requirement.md`](requirement.md) — the problem, roles, workflow, clarifying questions (with assumed answers), tech decisions.
2. [`docs/architecture.md`](docs/architecture.md) — big picture, tech choices, why Quartz.
3. Module specs, one `spec.md` per module, built in this order:

| # | Module | Spec |
|---|--------|------|
| 01 | Authentication, roles, user management | [modules/01-auth-and-users](modules/01-auth-and-users/spec.md) |
| 02 | Settings and rooms | [modules/02-settings-and-rooms](modules/02-settings-and-rooms/spec.md) |
| 03 | Candidate check-in and photo | [modules/03-candidate-checkin](modules/03-candidate-checkin/spec.md) |
| 04 | Interview lifecycle (state machine) | [modules/04-interview-lifecycle](modules/04-interview-lifecycle/spec.md) |
| 05 | Timers, overtime alerts, acknowledgement | [modules/05-timer-and-alerts](modules/05-timer-and-alerts/spec.md) |
| 06 | Email notifications | [modules/06-notifications-email](modules/06-notifications-email/spec.md) |
| 07 | Real-time updates (SSE) | [modules/07-realtime-updates](modules/07-realtime-updates/spec.md) |
| 08 | Dashboards | [modules/08-dashboards](modules/08-dashboards/spec.md) |
| 09 | Reports and export | [modules/09-reports-and-export](modules/09-reports-and-export/spec.md) |
| 10 | Audit log | [modules/10-audit-log](modules/10-audit-log/spec.md) |
| 11 | Privacy, security, retention | [modules/11-privacy-and-retention](modules/11-privacy-and-retention/spec.md) |

4. [`docs/getting-started.md`](docs/getting-started.md) — how the system will be started (planned; nothing runs yet) and whether the database is connected (it isn't).
5. Cross-cutting: [database schema](docs/database-schema.md) · [API reference](docs/api-reference.md) · [edge cases](docs/edge-cases.md) · [build plan & estimates](docs/build-plan.md) · [testing strategy](docs/testing-strategy.md)

## The system in one paragraph

A guard registers a candidate with a live photo, interviewer, room and allotted minutes. The **server** keeps the deadline. At the deadline it emails the interviewer an **Acknowledge** link, re-sending every minute (escalating to Admin/HR if ignored). Only after acknowledgement can the guard **extend by 15 min**, at most **twice**. After the second extension runs out the interview is **Terminated**, the interviewer is told the candidate must leave, and the guard gets a high-priority alert. The guard finally marks the candidate **Exited**.

## Diagrams

Diagrams are written in Mermaid and render directly on GitHub.
