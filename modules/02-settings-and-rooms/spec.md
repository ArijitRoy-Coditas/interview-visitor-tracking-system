# Module 02 — Settings and Rooms

**Build order:** 2 · **Depends on:** 01 · **Used by:** 03, 04, 05, 06, 11 · **MVP:** yes

## 1. Purpose

Give Admin/HR one place to change the numbers that drive the system (default time, reminder interval, extension length…) and to maintain the list of interview rooms that guards choose from.

## 2. Scope

**In:** typed system settings with validation and change history, room master data (create/rename/deactivate).
**Out:** per-interviewer or per-position different durations, room booking calendar.

## 3. User stories

**Admin / HR**
- As an admin, I set the default interview duration (e.g. 60 min) so guards don't type it every time.
- As an admin, I set the reminder interval, extension length and max extensions.
- As an admin, I add "Room 3B — 2nd floor" and deactivate a room under renovation.
- As an admin, I can see who changed a setting and when.

**Security Guard**
- As a guard, I pick from active rooms only, and I see which rooms look occupied right now.

## 4. Settings catalogue

Settings are stored as key/value rows but accessed through **typed** methods. Changes apply to **future** timers; an alert already in progress keeps the values it started with only where noted.

| Key | Type | Default | Valid range | Meaning |
|-----|------|---------|-------------|---------|
| `default_interview_minutes` | int | 60 | 5–480 | Prefilled allotted time (X) |
| `extension_minutes` | int | 15 | 1–60 | Length of each extension |
| `max_extensions` | int | 2 | 0–5 | Extensions allowed per interview |
| `reminder_interval_seconds` | int | 60 | 30–600 | Gap between unanswered reminders |
| `max_reminders` | int | 5 | 1–20 | Reminders after the first alert before giving up |
| `escalate_after_reminders` | int | 3 | 1–`max_reminders` | Send escalation to Admin/HR when this many reminders went unanswered |
| `escalation_emails` | list of email | *(all active Admins)* | — | Who receives escalations |
| `notify_admin_on_terminate` | bool | true | — | FYI copy of the "must leave" mail |
| `auto_start_minutes` | int | 5 | 0–60 | Auto switch Checked-In → In Interview (0 = immediately) |
| `eod_close_time` | time | 23:30 | — | Auto-close interviews still open (see Module 04) |
| `company_timezone` | tz id | Asia/Kolkata | valid IANA | Display/report time zone |
| `room_double_booking` | enum | `WARN` | `WARN` \| `BLOCK` | What happens if the room already holds a live interview |
| `ack_requires_login` | bool | false | — | If true, email link asks the interviewer to log in first |
| `retention_days` | int | 90 | 7–730 | Personal-data retention (Module 11) |
| `audit_retention_days` | int | 365 | 90–3650 | Audit log retention |
| `session_idle_minutes` | int | 60 | 5–720 | Idle timeout (Module 01) |

Rules: cross-field validation (e.g. `escalate_after_reminders ≤ max_reminders`); a value change is rejected with a clear message, never silently clamped.

**Snapshot rule:** at check-in the interview copies `allotted_minutes`. At alert creation the alert copies `reminder_interval_seconds`, `max_reminders`, `escalate_after_reminders`. So editing settings mid-alert cannot confuse a running cycle. `extension_minutes` and `max_extensions` are read **at the time** of the extension (and `max_extensions` is copied onto the interview at check-in so the cap cannot change under a running interview).

## 5. Data

`app_settings`: key (PK), value (text/JSON), updated_by, updated_at, version.
`settings_history` is **not** a separate table — each change is an audit-log entry with old/new value (Module 10).
`rooms`: id, name (unique, case-insensitive), location_note, active, created_at, updated_at.

## 6. API

| Method | Path | Role | Purpose |
|--------|------|------|---------|
| GET | `/api/admin/settings` | ADMIN | All settings with defaults and ranges |
| PUT | `/api/admin/settings` | ADMIN | Update one or more settings (validated together) |
| GET | `/api/settings/public` | any logged-in | Only what the UI needs: `default_interview_minutes`, `company_timezone`, `extension_minutes`, `max_extensions`, `room_double_booking` |
| GET | `/api/admin/rooms` | ADMIN | List rooms (incl. inactive) |
| POST | `/api/admin/rooms` | ADMIN | Create room |
| PATCH | `/api/admin/rooms/{id}` | ADMIN | Rename / change note |
| POST | `/api/admin/rooms/{id}/deactivate` | ADMIN | Hide from check-in (history kept) |
| POST | `/api/admin/rooms/{id}/activate` | ADMIN | Show again |
| GET | `/api/lookups/rooms` | GUARD, ADMIN | Active rooms + "occupied by" hint (live interview count) |

## 7. Low-level design (Java)

```
settings/
  SettingKey (enum: key, type, default, min, max)
  SettingsService          // get(SettingKey), getAll(), update(Map, actor) with validation; caches with invalidate-on-write
  SettingsValidator        // cross-field rules
  AppSetting (entity), AppSettingRepository
  SettingsController, PublicSettingsController
room/
  Room (entity), RoomRepository
  RoomService              // create/rename/activate/deactivate; occupancy(roomId)
  RoomAdminController, RoomLookupController
```

`SettingsService` exposes a **typed view** — `Settings s = settingsService.current();` with `s.reminderInterval()` (a `Duration`) so no other module parses strings.

## 8. Edge cases

| Case | Behaviour |
|------|-----------|
| Admin sets `max_extensions=0` | The first deadline is also the *last* one, so when it passes the interview goes straight to **Terminated** (no acknowledgement cycle, "must leave now" email). This keeps the rule uniform: *the last deadline → Terminated*. See [Module 04](../04-interview-lifecycle/spec.md). |
| Admin lowers reminder interval to 30 s during a live alert | Live alert unaffected (snapshot); new alerts use 30 s |
| Room deactivated while a candidate is inside it | Interview continues; room only disappears from the check-in dropdown |
| Duplicate room name differing by case/space | Rejected |
| Time zone changed | Only affects display and reports; stored times are UTC |
| Two admins save settings together | Optimistic lock on each key; second gets 409 |

## 9. Acceptance criteria

1. Changing `default_interview_minutes` changes the prefill for the **next** check-in only.
2. Invalid combination (`escalate_after_reminders > max_reminders`) is refused with a field-level message.
3. Every change shows in the audit log with old and new values.
4. A guard cannot call any `/api/admin/*` route.
5. Inactive rooms never appear in `/api/lookups/rooms` but still render in old interview records.

## 10. Tests

Unit: validator rules, typed accessors. Integration: update + read-back, cache invalidation, 403 for non-admin, optimistic lock. Snapshot test: change setting mid-alert and verify running alert unchanged (with Module 05).

## 11. Effort

Backend ~2 d · Frontend (settings form, rooms table) ~2 d · Tests ~0.5 d → **≈ 4.5 person-days**.
