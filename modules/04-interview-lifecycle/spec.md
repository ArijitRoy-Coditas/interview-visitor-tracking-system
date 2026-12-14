# Module 04 — Interview Lifecycle (State Machine, Extend, Exit)

**Build order:** 4 · **Depends on:** 01, 02, 10 · **Used by:** 03, 05, 07, 08, 09 · **MVP:** yes

## 1. Purpose

Own the *rules of an interview's life*: which status it is in, what is allowed next, who may do it, and what gets recorded. This is the single place that changes an interview's status. All other modules (timer, dashboards, check-in) ask this module to make changes.

## 2. Scope

**In:** statuses and transitions, commands (create, start, extend, exit, terminate, auto-close, force-exit), locking and idempotency, domain events, timeline of one interview.
**Out:** the clock and emails (Module 05/06), lists and reports (08/09).

## 3. User stories

**Security Guard**
- As a guard, I click **Extend** only when the interviewer has acknowledged, and I see how many extensions are left (e.g. "Extended 1/2").
- As a guard, I click **Mark Exit** at any time and the candidate leaves my list.
- As a guard, I get a clear, high-priority alert when an interview is **Terminated**.

**Interviewer**
- As an interviewer, I can tap **Start interview** when the candidate enters my room (optional).
- As an interviewer, I can see the status and remaining time of each of my candidates.

**Admin / HR**
- As an admin, I can force-exit a stale interview (e.g. guard forgot) with a mandatory note.
- As an admin, I can see the full timeline of any interview.

## 4. Statuses

| Status | Meaning | Colour |
|--------|---------|--------|
| `CHECKED_IN` | Registered at the gate; not yet in the interview | green |
| `IN_INTERVIEW` | Interview under way, still inside allotted time | green |
| `OVERTIME` | Deadline passed, candidate still inside, waiting for acknowledgement / extension | amber |
| `EXTENDED` | An extension is running. UI shows **Extended (n/max)** | amber-light |
| `TERMINATED` | Last allowed deadline passed; candidate must leave | red (pulsing) |
| `EXITED` | Candidate left; final state | grey |

`extensions_used` (0…`max_extensions`) is stored next to the status, so "Extended (1/2)" and "Overtime after extension 1" are both derived without extra statuses.

## 5. State diagram

```mermaid
stateDiagram-v2
    [*] --> CHECKED_IN : Guard checks in<br/>(deadline = now + X)

    CHECKED_IN --> IN_INTERVIEW : Interviewer taps Start<br/>or auto after auto_start_minutes

    CHECKED_IN --> OVERTIME : Deadline reached<br/>and extensions_used < max
    IN_INTERVIEW --> OVERTIME : Deadline reached<br/>and extensions_used < max

    OVERTIME --> EXTENDED : Guard clicks Extend<br/>(only after interviewer acknowledged)<br/>extensions_used + 1, deadline = now + 15 min

    EXTENDED --> OVERTIME : Extension ran out<br/>and extensions_used < max
    EXTENDED --> TERMINATED : Extension ran out<br/>and extensions_used = max

    CHECKED_IN --> TERMINATED : Deadline reached and max = 0
    IN_INTERVIEW --> TERMINATED : Deadline reached and max = 0

    CHECKED_IN --> EXITED : Guard marks exit
    IN_INTERVIEW --> EXITED : Guard marks exit
    OVERTIME --> EXITED : Guard marks exit
    EXTENDED --> EXITED : Guard marks exit
    TERMINATED --> EXITED : Guard marks exit

    EXITED --> [*]
```

**Walk-through with defaults (X = 60, 15-min extensions, max 2):**

| Clock | Event | Status |
|-------|-------|--------|
| 00:00 | Check-in | CHECKED_IN → (00:05) IN_INTERVIEW |
| 01:00 | 1st deadline | **OVERTIME**; alert cycle starts (Module 05) |
| 01:02 | Interviewer acknowledges; guard extends (ext 1) | **EXTENDED (1/2)**, new deadline 01:17 |
| 01:17 | Deadline | **OVERTIME** again; alert cycle again |
| 01:18 | Acknowledged; guard extends (ext 2) | **EXTENDED (2/2)**, deadline 01:33 |
| 01:33 | Deadline, no extensions left | **TERMINATED**; "must leave now" email; guard red alert |
| any | Guard marks exit | **EXITED** |

## 6. Transition rules (the table the code implements)

| # | From → To | Trigger / actor | Guard condition | Side effects |
|---|-----------|-----------------|-----------------|--------------|
| T1 | ∅ → CHECKED_IN | Guard (Module 03) | valid check-in | set `checked_in_at`, `deadline_at`, `max_extensions`; schedule deadline timer |
| T2 | CHECKED_IN → IN_INTERVIEW | System after `auto_start_minutes`, or Interviewer *Start* | status is CHECKED_IN | `started_at`; audit; SSE |
| T3 | CHECKED_IN / IN_INTERVIEW → OVERTIME | System: deadline timer (cycle 0) | `now ≥ deadline_at` and `extensions_used < max_extensions` | open alert (Module 05); `overtime_started_at` (first time); SSE |
| T4 | OVERTIME → EXTENDED | Guard *Extend* | **current alert acknowledged**, `extensions_used < max_extensions` | `extensions_used++`; `deadline_at = now + extension_minutes`; close alert as `EXTENDED`; `interview_extensions` row; schedule next deadline; audit |
| T5 | EXTENDED → OVERTIME | System: deadline timer | `now ≥ deadline_at` and `extensions_used < max_extensions` | open new alert (cycle n) |
| T6 | CHECKED_IN / IN_INTERVIEW / EXTENDED → TERMINATED | System: deadline timer | `now ≥ deadline_at` and `extensions_used = max_extensions` | `terminated_at`; email interviewer (+ Admin FYI); guard high-priority alert; close any open alert |
| T7 | any non-EXITED → EXITED | Guard *Mark Exit* (or Admin force, or EOD auto-close) | status ≠ EXITED | `exited_at`, `exited_by`, `exit_type`, `status_at_exit`; cancel timers; close open alert as `CLOSED_EXIT`; audit; SSE |

**Anything not in this table is rejected** with `409 Conflict` and a readable reason (e.g. "Interviewer has not acknowledged yet").

Idempotency: repeating a command that already happened (e.g. Mark Exit on an *Exited* interview, same Extend click twice) returns the current state with `200` and does **not** repeat side effects.

## 7. Functional requirements

| ID | Requirement |
|----|-------------|
| FR-LC-1 | Every transition runs in a DB transaction that first **locks the interview row** (`SELECT … FOR UPDATE`), re-reads state, validates the rule, then writes. |
| FR-LC-2 | Extension counts and limits are enforced **on the server only**; the button state in the UI is a convenience. |
| FR-LC-3 | `deadline_at` after extension = `now + extension_minutes` (assumption Q3). |
| FR-LC-4 | Mark Exit may carry an optional `exitedAt` (not before `checked_in_at`, not in the future) and a note, for when the guard records it late. Stored as given and flagged `exit_time_backdated`. |
| FR-LC-5 | **EOD auto-close:** at `eod_close_time` any interview not *Exited* becomes `EXITED` with `exit_type = AUTO_CLOSED` and appears in the Admin "needs review" list. |
| FR-LC-6 | **Admin force-exit** requires a note; `exit_type = ADMIN_FORCED`. |
| FR-LC-7 | Each transition publishes a domain event (`InterviewCheckedIn`, `InterviewStarted`, `InterviewOvertime`, `InterviewExtended`, `InterviewTerminated`, `InterviewExited`) after commit, used by SSE (07) and notifications (06). |
| FR-LC-8 | Optional (Phase 2): Interviewer can press **"Candidate already left"** → sets `left_flag` so the guard dashboard shows "Interviewer says candidate left — please verify and mark exit". It does **not** change the status; only the guard/admin can mark exit. |
| FR-LC-9 | Optimistic `version` column on the interview prevents stale-screen overwrites (409 → UI refreshes). |

## 8. Data

Tables `interviews`, `interview_extensions` (see [schema](../../docs/database-schema.md)).

Key `interviews` columns for this module: `status`, `extensions_used`, `max_extensions`, `allotted_minutes`, `deadline_at`, `current_cycle_no`, `checked_in_at`, `started_at`, `overtime_started_at`, `terminated_at`, `exited_at`, `exited_by`, `exit_type` (`NORMAL` | `AUTO_CLOSED` | `ADMIN_FORCED`), `status_at_exit`, `exit_time_backdated`, `left_flag`, `version`.

Derived (not stored): "early exit" = `exited_at < first deadline`; total minutes inside = `exited_at − checked_in_at`.

## 9. API

| Method | Path | Role | Purpose |
|--------|------|------|---------|
| POST | `/api/interviews/{id}/extend` | GUARD | Extend by `extension_minutes` (409 if not allowed) |
| POST | `/api/interviews/{id}/exit` | GUARD | Mark exit. Body (optional): `{exitedAt, note}` |
| POST | `/api/interviews/{id}/start` | INTERVIEWER (own) | Optional "Start interview" |
| POST | `/api/interviews/{id}/left-flag` | INTERVIEWER (own) | Phase 2: "Candidate already left" |
| POST | `/api/admin/interviews/{id}/force-exit` | ADMIN | Close a stale interview; `{note}` required |
| GET | `/api/interviews/{id}` | GUARD, ADMIN, INTERVIEWER (own) | One interview with current alert and extension info |
| GET | `/api/interviews/{id}/timeline` | ADMIN, INTERVIEWER (own), GUARD (while active) | Ordered events for that interview (from audit log) |

Example error (not acknowledged yet):
```json
{ "status": 409, "code": "EXTEND_NOT_ALLOWED",
  "message": "The interviewer has not acknowledged the overtime alert yet." }
```
Codes: `EXTEND_NOT_ALLOWED`, `MAX_EXTENSIONS_REACHED`, `ALREADY_EXITED`, `INVALID_STATE`, `STALE_VERSION`.

## 10. Low-level design (Java)

```
interview/
  Interview (entity)            // fields above; small behaviour methods are NOT here
  InterviewStatus (enum), ExitType (enum)
  InterviewRepository           // findByIdForUpdate(UUID) -> Optional<Interview>  (PESSIMISTIC_WRITE)
  InterviewExtension (entity), InterviewExtensionRepository
  InterviewStateMachine         // PURE logic: decide(Interview, Command, Instant now, Settings) -> Decision
                                //   Decision = Allowed(newStatus, effects[]) | Rejected(code, message)
  InterviewCommandService       // @Transactional: createCheckedIn, start, extend, exit, forceExit
  DeadlineHandler               // called by Module 05: onDeadline(interviewId, cycleNo) -> T3/T5/T6
  EndOfDayCloser                // scheduled: closes all open interviews (T7 AUTO_CLOSED)
  InterviewQueryService         // single-interview reads, timeline
  InterviewController, AdminInterviewController
  events/ InterviewEvent (sealed) + records, InterviewEventPublisher (after-commit)
```

`InterviewStateMachine` is a **pure function** (no DB, no clock — `now` passed in). That makes every row of the transition table a fast unit test.

`InterviewCommandService.extend(id, actor)` — pseudo-code:
```java
@Transactional
Interview extend(UUID id, AuthUser guard) {
  Interview iv = repo.findByIdForUpdate(id).orElseThrow(NotFound);
  OvertimeAlert alert = alertService.currentOpenAlert(iv);          // Module 05
  Decision d = machine.decide(iv, new Extend(alert), clock.instant(), settings.current());
  if (d.rejected()) throw new ConflictException(d.code(), d.message());
  iv.setStatus(EXTENDED); iv.incrementExtensions();
  iv.setDeadlineAt(now.plus(settings.extensionMinutes()));
  iv.setCurrentCycleNo(iv.getCurrentCycleNo() + 1);
  alertService.closeAsExtended(alert);
  extensionRepo.save(new InterviewExtension(iv, ...));
  audit.record(EXTENDED, iv, guard, details);
  events.afterCommit(new InterviewExtended(iv.getId()));            // → schedule timer, SSE
  return iv;
}
```

## 11. Edge cases

| Case | Behaviour |
|------|-----------|
| Guard clicks **Extend** at the same moment the interviewer's reminder fires | Row lock serialises: extend wins or loses cleanly; reminder handler re-checks and does nothing if the alert is closed |
| Guard double-clicks Extend | Second call sees `EXTENDED` with the new deadline → returns current state, no second extension |
| Guard clicks Extend while another guard's screen is stale | Optimistic version / server rules → 409 and the screen refreshes |
| Exit and deadline timer collide | Whoever gets the lock first; if exit first, timer handler sees `EXITED` → no-op; if timer first, then exit proceeds from OVERTIME/TERMINATED |
| Exit after Terminated | Normal T7; `status_at_exit = TERMINATED` (reports count it) |
| Guard forgets to exit | EOD auto-close + "needs review" list; Admin can force-exit |
| Candidate leaves early | Guard marks exit; `status_at_exit` shows IN_INTERVIEW; counted as on-time |
| Guard marks exit late (candidate left 20 min ago) | Optional `exitedAt` backdate with note; flagged |
| Extending when `max_extensions = 0` | Not possible; first deadline terminates (see Module 02) |
| Interviewer deactivated while interview live | Status machine unaffected; Module 05 routes alerts to Admin too |
| System clock jumps | All times from one injected `Clock`; deadline comparisons use stored `deadline_at` |

## 12. Acceptance criteria

1. Every transition in the table is accepted exactly as specified; every other combination is rejected (generated test over status × command matrix).
2. Extend fails with `EXTEND_NOT_ALLOWED` until the alert is acknowledged.
3. A third extension attempt fails with `MAX_EXTENSIONS_REACHED` (with default settings).
4. After the 2nd extension runs out the status is `TERMINATED` without any further user action.
5. Repeating Exit/Extend is safe (idempotent).
6. 50 parallel mixed commands on one interview never produce an invalid state or a duplicate extension.

## 13. Tests

- Unit: state-machine decision table (every cell), deadline maths.
- Integration: concurrent Extend/Exit/Deadline with `ExecutorService` + Testcontainers; idempotency.
- Property-style: random command sequences never violate invariants (`extensions_used ≤ max`, exited is terminal, deadline monotonic per cycle).

## 14. Effort

Backend ~6 d · Frontend (action buttons, status chips, timeline view) ~2 d · Tests ~3 d → **≈ 11 person-days**.
