# Edge Cases (consolidated)

Each module spec also lists its own edge cases. This page walks through the **five scenarios you named** step by step, then lists other cross-cutting cases.

Legend: ✅ system handles automatically · 👤 a person must act · 📝 recorded in audit log.

---

## 1. Interviewer never responds

**Timeline (defaults):**

| Time after deadline | System | Guard screen |
|---|---|---|
| 0 s | ✅ Alert email #1 📝 | amber **OVERTIME** "Waiting for interviewer…" |
| 60 s, 120 s | ✅ Reminder 1, 2 📝 | "Reminder 2 of 5" |
| 180 s | ✅ Reminder 3 + **escalation email to Admin/HR** (interviewer in CC) 📝 | **"Interviewer not responding"** |
| 240 s, 300 s | ✅ Reminder 4, 5 | same |
| 360 s | ✅ Alert marked **EXHAUSTED**, final notice to Admin/HR 📝 | **"Unacknowledged — contact HR"** |

What can happen next:
- 👤 Admin/HR phones the interviewer, then clicks **Acknowledge on behalf** (note required) 📝 → guard can Extend.
- 👤 Interviewer finally clicks the old link (still valid) → acknowledged → guard can Extend.
- 👤 Guard simply marks the candidate **Exited**.
- ❌ The guard can **not** extend without acknowledgement. ❌ The system does **not** auto-terminate because of silence.
- If nobody does anything, the interview stays amber/OVERTIME and is auto-closed at 23:30 and appears under **Needs review**.

If the interviewer's *email* failed (not just ignored): the outbox flags it, the guard sees "Email to interviewer failed — call them", and Admin is notified at once.

## 2. Guard forgets to mark exit

| Situation | Handling |
|---|---|
| Candidate left but interview is still running | Timers keep running → alert goes to the interviewer. Interviewer taps **"Candidate already left"** (Phase 2) → guard dashboard shows "Interviewer says candidate left — verify and mark exit" (status unchanged; only guard/admin can exit) |
| Guard realises 20 minutes later | **Mark Exit** with optional *actual exit time* (not future, not before check-in) + note → stored and flagged `exit_time_backdated` 📝 |
| Nobody notices until evening | ✅ At `eod_close_time` (23:30) all open interviews → **EXITED**, `exit_type = AUTO_CLOSED` 📝 and listed in Admin **Needs review**. Excluded from average-duration reports (counted separately) |
| Candidate is Terminated and guard never exits | Red alert stays on the guard board until exit; EOD auto-close as above |
| Admin spots a stale one during the day | **Force exit** with note 📝 |

## 3. Candidate leaves early

- Guard marks **Exited** at any time. In one transaction: status → EXITED, `exited_at`, timers cancelled, open alert closed (`EXITED`), SSE removes the card. 📝
- No overtime email is sent afterwards. A reminder already in flight checks the state under lock and does nothing.
- Reports: `status_at_exit` shows IN_INTERVIEW → counted as an on-time/early finish.
- If the interviewer finishes early but the candidate lingers in the building, the interview isn't ended automatically — only the guard's exit ends tracking (by design: tracks *building* presence).

## 4. Server restarts mid-timer

| Moment of the outage | What happens when it's back |
|---|---|
| Before the deadline | Quartz timers are rows in PostgreSQL → still scheduled, nothing lost |
| Deadline passed while down | On startup Quartz fires the misfired trigger ("fire now") and the reconcile job scans for overdue rows → alert opens within seconds. Email says "over time by N min" (computed from the real deadline) |
| Mid reminder sequence | **One** catch-up reminder is sent, schedule continues from now (no burst of 5) |
| Whole extension elapsed while down | State goes straight to the correct next step (e.g. **TERMINATED** + notice) |
| Crash **during** a handler | Transaction rolled back; state unchanged; retried by Quartz/reconcile |
| Crash after email queued, before SMTP send | Outbox row is committed → worker sends after restart |
| Crash after SMTP accepted, before marking SENT | Possible duplicate email after lease expiry (harmless; documented at-least-once) |
| Guard's browser open during restart | SSE reconnects, gets `resync`, reloads snapshot; countdowns use absolute deadlines so they're still correct |
| DB down | App is down too; health check fails; on recovery reconcile handles all overdue work |

Design guarantee: **database rows are the truth; timers are just alarm clocks; handlers are idempotent.**

## 5. Interviewer has two candidates at once

- Each interview has its **own** deadline, alert, reminders, escalation count and acknowledgement. They never share state.
- Emails are separate, with distinct subjects: `… — Asha Verma, Room 3B` vs `… — Rahul Shah, Room 2A`.
- The Acknowledge page shows **both** pending alerts with *Acknowledge* per candidate and **Acknowledge all**; each acknowledgement is audited separately.
- Each acknowledgement only unlocks **Extend** for *that* candidate.
- Interviewer dashboard lists both under "Pending acknowledgements".
- Room double-booking rule is separate: two candidates in the **same** room triggers the `WARN`/`BLOCK` setting at check-in.

---

## 6. More edge cases

### Time and extension
| Case | Handling |
|---|---|
| Guard clicks Extend twice / two guards click | Row lock + `UNIQUE (interview_id, extension_no)` → one extension; second gets current state |
| Extend clicked before acknowledgement (hacked client) | Server rejects `EXTEND_NOT_ALLOWED` |
| Extend when alert exhausted but later acknowledged | Allowed once acknowledged |
| Third extension attempt | `MAX_EXTENSIONS_REACHED` |
| Acknowledged long after deadline (e.g. 8 min) | Extension is **15 min from the click** (assumption Q3), so candidate gets real time; documented |
| `max_extensions = 0` | First deadline → TERMINATED directly |
| Exit and deadline fire in the same second | Lock order decides; both outcomes are valid and consistent |
| Clock changes (NTP jump) | Stored UTC instants + injected Clock; ±1 s tolerance; monitoring on NTP |

### Acknowledgement links
| Case | Handling |
|---|---|
| Old link (cycle 0) used during cycle 1 | "Outdated alert" page |
| Link opened by an email scanner | `GET` shows a page only; nothing acknowledged |
| Link forwarded to someone else | Works (convenience trade-off); IP/UA audited; optional `ack_requires_login` |
| Link after exit / termination | Polite informational page |
| Acknowledge clicked twice | Idempotent success |
| Interviewer deactivated | Alerts also go to Admin from the start |

### Check-in
| Case | Handling |
|---|---|
| Double tap / network retry | `clientRequestId` idempotency |
| Candidate already inside | Duplicate rule by phone/email |
| Camera blocked / no HTTPS | Message + file-picker fallback |
| Photo uploaded but DB insert failed | Immediate delete or orphan sweeper |
| Interviewer or room deactivated mid-form | Server validates again → clear error |
| Interviewer unavailable/on leave | Admin deactivates → not selectable; existing interviews still alert Admin too |

### Email
| Case | Handling |
|---|---|
| SMTP outage | Outbox retries with back-off; stale reminders superseded; FAILED → banner + guard "call them" |
| Wrong/typo email address | Validated on user creation; FAILED path as above |
| Spam folder | SPF/DKIM/DMARC, allow-list sender, escalation + guard phone fallback |
| Provider rate limit | Worker honours 4xx back-off |

### Real time and devices
| Case | Handling |
|---|---|
| Tablet sleeps / Wi-Fi drops | SSE reconnect + resync; polling fallback + "offline" indicator |
| Browser tab throttled in background | Countdown computed from absolute time each render |
| Guard desk device clock wrong | Server-offset corrected |
| Two guards, two tablets | Both live; server arbitrates actions |
| Sound blocked | Visual alert always; "Enable sound" button |

### Data and privacy
| Case | Handling |
|---|---|
| Retention job crash | Idempotent, resumes next night, alert if overdue |
| Candidate asks for deletion today | Admin **Erase now** (not while inside) |
| Purged candidate in old reports | Stats remain, name shows "Purged" |
| Photo URL shared | Expires in ≤ 60 s / needs session |
| Backup contains purged data | Expires with backup (≤ 35 d), documented in privacy notice |

### Operations
| Case | Handling |
|---|---|
| Quartz node dies in cluster | Another node takes over (cluster mode) |
| Migration deployed while timers pending | Backward-compatible migrations; job data holds only ids |
| Time zone / DST | Storage in UTC; display zone configurable; interview durations measured in elapsed time, not wall-clock |
| Load spike: 100 deadlines same minute | Thread pool + batch outbox; target all alerts queued < 5 s |
