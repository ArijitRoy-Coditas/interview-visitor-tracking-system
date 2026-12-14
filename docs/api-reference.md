# API Reference (consolidated)

Base path `/api`. JSON in/out except check-in (multipart), SSE and file downloads.
Auth: session cookie + CSRF header on every non-GET (except the two public token endpoints, which use their own token + rate limit).
Errors: `{ "status": 409, "code": "EXTEND_NOT_ALLOWED", "message": "…", "traceId": "…" }`.
Legend — **G** = GUARD, **I** = INTERVIEWER, **A** = ADMIN, *own* = only records assigned to the caller.

## Authentication and users — Module 01
| Method | Path | Role | Purpose |
|--------|------|------|---------|
| POST | `/api/auth/login` | public | Login |
| POST | `/api/auth/logout` | any | Logout |
| GET | `/api/auth/me` | any | Current user and role |
| POST | `/api/auth/change-password` | any | Change own password |
| POST | `/api/auth/forgot-password` | public | Request reset email |
| POST | `/api/auth/reset-password` | public (token) | Set new password |
| GET | `/api/admin/users` | A | List/filter users |
| POST | `/api/admin/users` | A | Create user + invite |
| GET | `/api/admin/users/{id}` | A | User detail |
| PATCH | `/api/admin/users/{id}` | A | Edit name/phone/role |
| POST | `/api/admin/users/{id}/deactivate` | A | Deactivate |
| POST | `/api/admin/users/{id}/activate` | A | Activate |
| POST | `/api/admin/users/{id}/unlock` | A | Clear lockout |
| POST | `/api/admin/users/{id}/resend-invite` | A | New invite link |
| GET | `/api/lookups/interviewers` | G, A | Active interviewers for dropdown |

## Settings and rooms — Module 02
| Method | Path | Role | Purpose |
|--------|------|------|---------|
| GET | `/api/admin/settings` | A | All settings |
| PUT | `/api/admin/settings` | A | Update settings |
| GET | `/api/settings/public` | any | UI-needed settings |
| GET | `/api/admin/rooms` | A | List rooms |
| POST | `/api/admin/rooms` | A | Create room |
| PATCH | `/api/admin/rooms/{id}` | A | Edit room |
| POST | `/api/admin/rooms/{id}/deactivate` | A | Hide room |
| POST | `/api/admin/rooms/{id}/activate` | A | Show room |
| GET | `/api/lookups/rooms` | G, A | Active rooms + occupancy |

## Check-in — Module 03
| Method | Path | Role | Purpose |
|--------|------|------|---------|
| POST | `/api/guard/check-ins` | G | Register candidate (multipart: `data` + `photo`) |
| GET | `/api/interviews/{id}/photo` | G (active), I (own), A | Candidate photo (no-store) |

## Interview lifecycle — Module 04
| Method | Path | Role | Purpose |
|--------|------|------|---------|
| GET | `/api/interviews/{id}` | G, I (own), A | One interview |
| GET | `/api/interviews/{id}/timeline` | A, I (own), G (active) | Timeline from audit log |
| POST | `/api/interviews/{id}/start` | I (own) | Mark interview started |
| POST | `/api/interviews/{id}/extend` | G | Extend by `extension_minutes` (only after acknowledgement) |
| POST | `/api/interviews/{id}/exit` | G | Mark exit (optional `exitedAt`, `note`) |
| POST | `/api/interviews/{id}/left-flag` | I (own) | Phase 2: "candidate already left" |
| POST | `/api/admin/interviews/{id}/force-exit` | A | Close stale interview (note required) |

## Timers, alerts, acknowledgement — Module 05
| Method | Path | Role | Purpose |
|--------|------|------|---------|
| GET | `/api/public/acks/{token}` | public (token) | Preview for acknowledge page |
| POST | `/api/public/acks/{token}` | public (token) | Acknowledge (`{all:true}` optional) |
| POST | `/api/interviews/{id}/acknowledge` | I (own) | Acknowledge from dashboard |
| POST | `/api/admin/alerts/{alertId}/acknowledge` | A | Acknowledge on behalf (note required) |
| GET | `/api/interviews/{id}/alerts` | A, I (own) | Alert history |
| GET | `/api/admin/system/timers` | A | Timer health |

## Email — Module 06
| Method | Path | Role | Purpose |
|--------|------|------|---------|
| GET | `/api/admin/emails` | A | Email log search |
| GET | `/api/admin/emails/{id}` | A | Email + attempts |
| POST | `/api/admin/emails/{id}/resend` | A | Resend |
| GET | `/api/admin/emails/stats` | A | Counts by status |

## Real time — Module 07
| Method | Path | Role | Purpose |
|--------|------|------|---------|
| GET | `/api/events/stream` | G, I, A | SSE stream (filtered by role/owner) |

## Dashboards — Module 08
| Method | Path | Role | Purpose |
|--------|------|------|---------|
| GET | `/api/guard/interviews` | G, A | Everyone still inside as `InterviewCard[]`, most urgent first (the spec's `/api/guard/dashboard`; counters are computed by the client) |
| GET | `/api/interviewer/interviews?scope=active\|history` | I | Own interviews as `{items,total}`; `history` takes `from,to` (check-in dates, company zone), `page,size` and is newest exit first (the spec's `/api/interviewer/dashboard` and `/history`) |
| GET | `/api/admin/dashboard` | A | KPI tiles: `insideNow` (not exited), `overtime` (status OVERTIME, same as the Guard counter), `terminated`, `checkInsToday` (company-zone day), `emailsFailed` (FAILED in the last 7 days that no later re-send has resolved), `unacknowledgedAlerts` (OPEN alerts of interviews not exited), `serverNow` |
| GET | `/api/admin/interviews` | A | `{items: InterviewCard[], total, page, size}`. Filters (all optional, ANDed): `from,to` check-in dates inclusive in the company zone, `interviewerId`, `roomId`, `status` (comma list, case-insensitive), `q` (name, reference or position; `%` and `_` are literal). `sort=field,asc\|desc` with field one of `checkedInAt` (default, desc), `ref`, `candidate`, `interviewer`, `room`, `status` (urgency order); `page` (0-based), `size` (default 25, max 100). Unknown status or sort: 400 `BAD_STATUS` / `BAD_SORT` |
| GET | `/api/admin/interviews/needs-review` | A | `{items: {card, reasons[]}[], total, page, size}`: interviews checked in during the last `days` (default 7, 1-90) that were `AUTO_CLOSED` or `ADMIN_FORCED`, had a back-dated exit, an alert nobody answered (`exhausted_at`), or an unresolved FAILED email. `reasons` is any of `AUTO_CLOSED, ADMIN_FORCED, BACKDATED_EXIT, ALERT_EXHAUSTED, EMAIL_FAILED`. Newest check-in first |
| GET | `/api/admin/interviews/{id}` | A | `{card, candidate{phone,email,idProofType,idProofLast4,purged}, checkedInBy, exitedBy, exitNote, extensions[], alerts[], emails[]}`. Never the ID number or its ciphertext. The drawer adds `GET /api/interviews/{id}/timeline` and the photo URL from `card.photoUrl` |

The drawer's two Admin actions are the existing `POST /api/admin/alerts/{alertId}/acknowledge` and `POST /api/admin/interviews/{id}/force-exit`, both with a mandatory `{note}`.

## Reports and export — Module 09
All endpoints are Admin only (Guard/Interviewer 403, anonymous 401) and answer with `Cache-Control: no-store`. They share one set of filter parameters:
`from`, `to` (**required**, ISO dates, inclusive check-in days in the company time zone, at most 366 days), and optional `interviewerId`, `roomId`, `status` (comma list, as in the dashboard), `position` (case-insensitive "contains"; `%` and `_` are literal). Errors: 400 `RANGE_REQUIRED`, `BAD_RANGE` (to before from), `RANGE_TOO_LONG`, `BAD_STATUS`.

| Method | Path | Purpose |
|--------|------|---------|
| GET | `/api/admin/reports/summary` | `{range{from,to,timeZone,days}, stats, extensionUsage[{extensions,interviews}], peakHours[24]}` (check-ins per company-zone hour) |
| GET | `/api/admin/reports/by-interviewer` | `{range, dimension, rows[{id,label,stats}]}`, most interviews first |
| GET | `/api/admin/reports/by-room` | same shape, per room |
| GET | `/api/admin/reports/by-position` | same shape, per position (not in the spec's list; the user stories ask for it). Free text, grouped case-insensitively, `id` absent |
| GET | `/api/admin/reports/by-day` | `{range, points[{date,stats}]}`: one point per company-zone day of the range, days without check-ins included (zero interviews, no averages) |
| GET | `/api/admin/reports/response-times` | `{range, alerts, acknowledged, unanswered, escalations, avgSeconds, medianSeconds, p90Seconds, byEmailLink, byDashboard, byAdminOnBehalf}` |
| GET | `/api/admin/exports/interviews` | File download. `format=csv\|xlsx` (default csv), `includeContact=true\|false` (default false) plus the filters |

**`stats`** (durations in seconds; a number that cannot be computed is *absent*, never 0 - the UI shows a dash; percentages are 0-100 with one decimal):
`interviews` (checked in inside the range), `open` (not exited), `exited`, `normalExits` (exit_type NORMAL and not back-dated), `excluded` (= exited - normalExits: auto-closed, admin-forced and back-dated exits = the dashboard's "needs review" exits), `avgDurationSeconds` / `medianDurationSeconds` / `p90DurationSeconds` (exited_at - checked_in_at over `normalExits` only), `overtime` / `overtimePct` (overtime_started_at set; % of all interviews), `terminated` / `terminatedPct`, `alerts`, `acknowledged`, `unanswered` (exhausted_at set), `escalations` (escalated_at set), `avgAckSeconds` (acknowledged_at - opened_at over acknowledged alerts, all ack methods). Alerts are those of the interviews in the range.

**Export.** Columns: Ref, Candidate, Position, Interviewer, Room, [Phone, Email only with `includeContact=true`], Check-in, Exit, Duration (min), Status at exit, Extensions used, Overtime started, Terminated (Yes/No), Ack time (s), Exit type, Current status. Times are company-zone local time (the zone is in the column title; in XLSX they are real date cells). Duration is shown for every exited interview (check `Exit type` to filter the odd ones out); an interview still inside has no exit/duration and `Current status` says so. `Ack time (s)` = the first acknowledged alert of the interview. A purged candidate shows "Purged" with blank contact. The ID number and the photo are never exported. CSV: UTF-8 with BOM, CRLF; every text cell starting with `= + - @ TAB CR` gets a leading `'` (XLSX too); numbers are real numbers. Rows are read through a database cursor (fetch size 500) and written as they come (XLSX via a streaming workbook), so memory stays flat. Response headers: `Content-Disposition: attachment; filename="interviews_<from>_to_<to>.<ext>"`, `Cache-Control: no-store`, `X-Export-Rows`.
Refusals come before the first byte as normal JSON errors: 400 (as above, plus `BAD_FORMAT`) and **413 `EXPORT_TOO_LARGE`** over 50 000 rows (message says to narrow the filter). Every export that starts is audited as `EXPORT_CREATED` (`details`: kind, format, rows, includeContact, filters); a refused one is not.

## Audit — Module 10
| Method | Path | Role | Purpose |
|--------|------|------|---------|
| GET | `/api/admin/audit` | A | Search audit log |
| GET | `/api/admin/audit/export` | A | CSV export |

## Privacy — Module 11
| Method | Path | Role | Purpose |
|--------|------|------|---------|
| POST | `/api/admin/candidates/{id}/erase` | A | Erase candidate now |
| GET | `/api/admin/candidates/{id}/id-number` | A | Reveal ID number (audited) |
| GET | `/api/admin/privacy/retention-status` | A | Purge status |
| POST | `/api/admin/privacy/retention-run?dryRun=true\|false` | A | Run purge now / dry-run. Returns `{dryRun, candidatesDue, purged, failed, stoppedEarly, auditRows, orphanPhotos, dueRefs}`; 409 `RETENTION_RUNNING` if a run is in progress |
| GET | `/api/admin/privacy/candidates?q=` | A | (extra) Find candidates for erasure/reveal by name, ref, position, phone or email (>= 2 chars, max 25; never returns contact details). Erase errors: 400 `REASON_REQUIRED`, 409 `CANDIDATE_INSIDE`, 409 `ALREADY_PURGED` |

## Operations
| Method | Path | Role | Purpose |
|--------|------|------|---------|
| GET | `/actuator/health` | internal network / ops | Liveness + readiness (DB, scheduler, outbox) |
| GET | `/actuator/prometheus` | internal network / ops | Metrics |

## Role access matrix (summary)

| Area | Guard | Interviewer | Admin |
|------|:-----:|:-----------:|:-----:|
| Check-in, Extend, Exit | ✅ | ❌ | ❌ (force-exit only) |
| Acknowledge | ❌ | ✅ own (or email link) | ✅ on behalf |
| Start interview / left flag | ❌ | ✅ own | ❌ |
| Live list of inside candidates | ✅ all active | ✅ own | ✅ all |
| History | ❌ | ✅ own | ✅ all |
| Reports, export, audit, email log | ❌ | ❌ | ✅ |
| Users, rooms, settings, privacy tools | ❌ | ❌ | ✅ |

A generated **authorisation test** calls every endpoint above with every role and asserts this matrix.
