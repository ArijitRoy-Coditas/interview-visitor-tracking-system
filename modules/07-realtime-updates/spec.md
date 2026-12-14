# Module 07 — Real-time Updates (SSE)

**Build order:** 7 · **Depends on:** 01, 04, 05 · **Used by:** 08 · **MVP:** yes

## 1. Purpose

Dashboards must update **by themselves**: a new check-in appears, a status turns amber, a red Terminated alert pops up — with no manual refresh.

## 2. Scope

**In:** one SSE stream per logged-in browser, role-filtered events, reconnect/resync, heartbeat, multi-instance fan-out option.
**Out:** two-way chat, push notifications to closed browsers (email covers that).

## 3. User stories

- **Guard:** the list updates live when an interviewer acknowledges, so I can press Extend without asking anyone.
- **Guard:** a high-priority alert appears instantly when an interview is terminated.
- **Interviewer:** my dashboard shows a new candidate the second the guard saves the check-in.
- **Admin:** counters (inside now, overtime now) change live; I see an email-failure banner immediately.
- **Everyone:** if my tablet sleeps or Wi-Fi drops, the screen catches up by itself when it's back.

## 4. Why SSE (not WebSocket)

We only push **server → browser**; browser actions are normal REST calls. SSE is plain HTTP, reconnects automatically, works through proxies, and sends the session cookie (EventSource cannot set an `Authorization` header — one reason Module 01 uses cookie sessions).

## 5. Event model

Endpoint: `GET /api/events/stream` (`text/event-stream`). Each event: `id`, `event` (type), `data` (small JSON).

| Event | Sent to | Payload (no phone/email/ID number) |
|-------|---------|------------------------------------|
| `interview.created` | Guard, Admin, assigned Interviewer | Summary: id, ref, name, photo URL path, room, interviewer, status, deadline, extensions_used/max |
| `interview.updated` | same | Same summary (status/deadline changes: started, overtime, extended, terminated) |
| `interview.exited` | same | id, exited_at |
| `alert.opened` / `alert.reminder` / `alert.escalated` / `alert.exhausted` | Guard, Admin, assigned Interviewer | interviewId, alert state, reminders_sent |
| `alert.acknowledged` | Guard, Admin, assigned Interviewer | interviewId, at, by |
| `interview.terminated` | Guard, Admin, assigned Interviewer | interviewId — Guard UI treats as **high priority** |
| `email.failed` | Guard (alert emails only), Admin | interviewId?, type |
| `resync` | all | "You may have missed events — reload snapshot" |
| `ping` (comment line) | all | heartbeat every 20 s |

Every summary carries `serverNow` so the browser can correct its clock offset for countdowns.

**Who gets what** is decided on the server from the authenticated user: Guard → all active interviews; Interviewer → only interviews where `interviewer_id = me`; Admin → all. A client cannot ask for more.

## 6. Functional requirements

| ID | Requirement |
|----|-------------|
| FR-RT-1 | Authenticated cookie session required; closing/deactivating a user's session closes the stream. |
| FR-RT-2 | Events are published **after DB commit** (never for a rolled-back change). |
| FR-RT-3 | Each event has a monotonically increasing id. The server keeps the last **1,000 events (≈ 10 min)** in memory. On reconnect the browser sends `Last-Event-ID`; the server replays what it still has, otherwise sends `resync`. |
| FR-RT-4 | On `resync`, on tab becoming visible again, and after reconnect, the client reloads the snapshot endpoint (Module 08) — the snapshot is always the truth, events are an optimisation. |
| FR-RT-5 | Heartbeat every 20 s keeps proxies from closing the stream; `X-Accel-Buffering: no`. |
| FR-RT-6 | Max **5** concurrent streams per user; oldest is closed beyond that. |
| FR-RT-7 | **Fallback:** if the stream cannot connect for 30 s, the client polls the snapshot every 15 s and shows a small "Live updates offline" indicator. |
| FR-RT-8 | Heartbeats/stream activity do **not** extend the login session idle timer (Module 01). |
| FR-RT-9 | Multi-instance (Phase 3): publish through PostgreSQL `LISTEN/NOTIFY` (or Redis pub/sub if ever added) so each instance relays to its own connected browsers. MVP: one instance, in-memory hub. |

## 7. Data

No tables. In-memory ring buffer and emitter registry. (Phase 3: `NOTIFY` payloads carry only ids.)

## 8. API

| Method | Path | Role | Purpose |
|--------|------|------|---------|
| GET | `/api/events/stream` | GUARD, INTERVIEWER, ADMIN | SSE stream (filtered by role/owner) |

## 9. Low-level design (Java)

```
realtime/
  SseController               // GET /api/events/stream, accepts Last-Event-ID, returns SseEmitter(timeout = 0 / long)
  SseHub                      // register(user, emitter), unregister, broadcast(RealtimeEvent), replaySince(id)
  EventRingBuffer             // bounded, thread-safe
  RealtimeEvent (record)      // id, type, payload, audience (Audience.GUARDS | ADMINS | INTERVIEWER(userId))
  RealtimePublisher           // @TransactionalEventListener(AFTER_COMMIT) on domain events → builds RealtimeEvent
  Audience / AudienceMatcher  // decides whether a given subscriber may receive the event
  HeartbeatScheduler          // @Scheduled 20 s ping
  SessionClosedListener       // closes emitters when session invalidated
```

Browser side:
```
useLiveEvents()  // wraps EventSource; exponential reconnect (1s→30s); on event → patch TanStack Query cache;
                 // on resync/visibilitychange/reconnect → invalidate snapshot queries
useServerClock() // offset = serverNow − Date.now(); countdown = deadline − (Date.now() + offset)
```

## 10. Edge cases

| Case | Behaviour |
|------|-----------|
| Tablet sleeps for an hour | Stream dropped; on wake: reconnect → `resync` → full snapshot |
| Browser clock wrong by minutes | Countdown uses server offset, so it stays right |
| Event arrives before the snapshot it refers to | Client patches only if the interview is known, else refetches that interview |
| Slow client / full buffer | Server drops that emitter (client reconnects and resyncs); never blocks the publisher |
| Two guard tablets open | Both receive the same events; actions remain safe because the server validates every command (409 → refresh) |
| Server restart | Streams break; clients reconnect; buffer is empty → `resync` |
| Proxy kills idle connections | Heartbeat every 20 s prevents it |
| Interviewer reassigned? (not supported in MVP) | n/a |
| Many events at once (e.g. 100 deadlines) | Small payloads; per-emitter send is async; coalesce duplicate `interview.updated` for the same id within 200 ms |

## 11. Security & privacy

- Audience filtering is in the **server**; interviewer cannot see other interviewers' candidates even by editing client code.
- Payloads exclude phone, email, ID number. Photos are only a path requiring authorisation.
- Stream URL has no token in the query string (cookie auth only), so it doesn't leak into logs.

## 12. Acceptance criteria

1. Two browsers (Guard + Interviewer) see a check-in within 1 s without refresh.
2. Interviewer A's browser never receives events for Interviewer B's candidates (automated test).
3. After disabling the network for 2 minutes and re-enabling, the dashboard is correct without a reload.
4. Terminated alert reaches the guard screen within 2 s of the state change.
5. Deactivating a user closes their stream.

## 13. Tests

Unit: `AudienceMatcher`, ring buffer replay. Integration: Spring `WebTestClient`/SSE client with two roles, `Last-Event-ID` replay, resync when buffer overflowed. E2E (Playwright): drop network offline/online, assert catch-up.

## 14. Effort

Backend ~3 d · Frontend hook + cache patching + offline indicator ~2 d · Tests ~1.5 d → **≈ 6.5 person-days**.
