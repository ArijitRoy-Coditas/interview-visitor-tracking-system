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
| Method | Path | Role | Purpose |
|--------|------|------|---------|
| GET | `/api/admin/reports/summary` | A | Averages and counts |
| GET | `/api/admin/reports/by-interviewer` | A | Per interviewer |
| GET | `/api/admin/reports/by-room` | A | Per room |
| GET | `/api/admin/reports/by-day` | A | Time series |
| GET | `/api/admin/reports/response-times` | A | Acknowledgement times |
| GET | `/api/admin/exports/interviews` | A | CSV/XLSX download |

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
| POST | `/api/admin/privacy/retention-run` | A | Run purge now / dry-run |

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
