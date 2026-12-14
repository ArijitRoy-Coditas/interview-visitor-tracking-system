# Module 08 — Dashboards (Guard, Interviewer, Admin)

**Build order:** 8 · **Depends on:** 01–07 · **MVP:** Guard + Interviewer dashboards and a basic Admin list; richer Admin screens in Phase 2

## 1. Purpose

Give each role exactly the screen they need, live, readable at a glance, and usable on a desktop, tablet or phone.

## 2. Scope

**In:** React screens and the read APIs ("snapshots") behind them for Guard, Interviewer, Admin; role-based routing; responsive layout; accessibility; alert presentation.
**Out:** reports/exports (Module 09), audit log screen (Module 10), settings/user screens (Modules 01/02 provide the forms; they're linked from the Admin menu).

## 3. User stories

**Security Guard**
- See all candidates inside, **most urgent first**, each with photo, name, room, interviewer, countdown and a colour-coded status chip.
- Press **Extend** (enabled only when allowed) and **Mark Exit** with big touch-friendly buttons.
- Be unmistakably alerted when an interview is **Terminated**.
- Start a new check-in from the same screen.

**Interviewer**
- See today's candidates assigned to me with status and time left.
- See **pending acknowledgements** at the top with one **Acknowledge** button each.
- Browse my **history** (date range, status).

**Admin / HR**
- See live counters and a full, filterable candidate table (date, interviewer, status, room, text search).
- See "needs review" items (auto-closed, backdated exits, exhausted alerts, failed emails).
- Open any interview to see its timeline.

## 4. Screens

### 4.1 Guard dashboard

```
┌────────────────────────────────────────────────────────────────────┐
│ [+ New check-in]          Inside: 12   Overtime: 2   Terminated: 1 │  ← header, live counters
├────────────────────────────────────────────────────────────────────┤
│ ⛔ TERMINATED — Asha Verma (Room 3B): candidate must leave now     │  ← sticky red banner (sound/vibrate)
├────────────────────────────────────────────────────────────────────┤
│ ┌──────┐  Rahul Shah · Java Developer          [ OVERTIME ] amber  │
│ │photo │  Room 2A · Interviewer: P. Mehta       +03:12 over        │
│ └──────┘  Waiting for interviewer…  (reminder 2 of 5)              │
│           [ Extend (needs ack) — disabled ]        [ Mark Exit ]   │
├────────────────────────────────────────────────────────────────────┤
│ ┌──────┐  Neha Rao · QA Engineer               [ IN INTERVIEW ]    │
│ │photo │  Room 1C · Interviewer: S. Iyer         green   38:20 left│
│ └──────┘                                         [ Mark Exit ]     │
└────────────────────────────────────────────────────────────────────┘
```

Rules:
- **Sort:** Terminated → Overtime → Extended → others by least time remaining.
- **Colour + icon + text** for status (never colour alone — accessibility, colour-blind guards): green = on time, amber = overtime/extended, red = terminated, grey = exited (not shown).
- **Extend** button states: *disabled* with the reason ("Waiting for interviewer", "Interviewer not responding — contact HR", "No extensions left") or *enabled* ("Extend +15 min (1 of 2 used)"). The server still validates.
- **Mark Exit** asks "Mark Asha Verma as exited?" (one confirm tap) to prevent accidental taps.
- **Terminated alert:** sticky full-width red banner, pulsing; optional alarm sound (guard taps "Enable sound" once at shift start because browsers block auto-sound) and device vibration; remains until the candidate is marked exited.
- Countdown format `mm:ss` (or `h:mm:ss`), counts down to 0, then shows `+mm:ss over`. Driven by `deadline_at` and the server clock offset (Module 07).
- Guards only see **active** (not exited) interviews; no history, no phone/email on the list (shown in a detail drawer on tap, minimised).
- Touch targets ≥ 48 px; works in landscape tablet (card grid, 2–3 columns) and phone (single column).

### 4.2 Interviewer dashboard
Sections: **Pending acknowledgements** (red/amber cards with big **Acknowledge** buttons) → **Today** (my candidates with status, room, time left; optional **Start interview**; Phase 2 **Candidate already left**) → **History** (table with filters and paging). Same live updates, only my data.

### 4.3 Admin dashboard
Top KPI tiles (live): inside now · in overtime · terminated · check-ins today · emails failed · unacknowledged alerts. Below: **candidate table** (server-side filter/sort/paging) with filters date range, interviewer, status, room, search by name/ref. Row → drawer with photo, all times, extension history, alert/ack history, emails sent and **timeline**. Side menu: Users, Rooms, Settings, Reports & Export, Audit log, Email log, System health.
**Needs review** tab: auto-closed, force-exited, backdated exits, exhausted alerts, failed emails.

## 5. Functional requirements

| ID | Requirement |
|----|-------------|
| FR-DB-1 | After login the SPA calls `/api/auth/me` and routes to the role's home; other roles' routes are unreachable (UI) **and** rejected (API). |
| FR-DB-2 | Each dashboard loads a **snapshot** then applies live events (Module 07). Snapshot is re-fetched on resync/visibility. |
| FR-DB-3 | Snapshot DTOs are role-specific and minimal (e.g. Guard list excludes phone/email/ID). |
| FR-DB-4 | Admin table uses server-side pagination (default 25) with filters and sort; filters are in the URL so a view can be bookmarked/shared. |
| FR-DB-5 | Responsive breakpoints: ≥1024 px desktop, 600–1023 px tablet, <600 px phone. |
| FR-DB-6 | Accessibility target WCAG 2.1 AA: keyboard operable, `aria-live="assertive"` for Terminated alert, visible focus, contrast ≥ 4.5:1. |
| FR-DB-7 | Optimistic UI is **not** used for Extend/Exit; buttons show a spinner and wait for the server (the server is the authority), then the SSE event confirms. |
| FR-DB-8 | Idle/expired session → clean redirect to login preserving the destination. |
| FR-DB-9 | Time displays in the company time zone; dates in the table use a 24-hour clock. |

## 6. API (read side)

| Method | Path | Role | Purpose |
|--------|------|------|---------|
| GET | `/api/guard/dashboard` | GUARD | Active interviews (sorted), counters, `serverNow` |
| GET | `/api/interviewer/dashboard` | INTERVIEWER | Own pending acknowledgements + today's candidates, `serverNow` |
| GET | `/api/interviewer/history` | INTERVIEWER | Own past interviews; `from,to,status,page,size` |
| GET | `/api/admin/dashboard` | ADMIN | KPI tiles |
| GET | `/api/admin/interviews` | ADMIN | Search/filter/sort/page all interviews (`from,to,interviewerId,roomId,status,q,page,size,sort`) |
| GET | `/api/admin/interviews/needs-review` | ADMIN | Items needing attention |
| GET | `/api/admin/interviews/{id}` | ADMIN | Full detail (same as `/api/interviews/{id}` + ID last4) |

Command endpoints used by buttons are in modules 03/04/05.

## 7. Low-level design

**Backend**
```
dashboard/
  GuardDashboardController, InterviewerDashboardController, AdminDashboardController
  DashboardQueryService        // read models with JPQL/SQL projections (no entities leaked)
  dto/ GuardCardDto, InterviewerCardDto, AdminRowDto, KpiDto
  InterviewSearchSpec          // JPA Specification / jOOQ conditions for filters
```
Queries use indexes on `(status)`, `(interviewer_id, checked_in_at)`, `(checked_in_at)`, `(room_id)`.

**Frontend (React + TypeScript + Vite)**
```
src/
  app/        router (role-guarded routes), auth context (/api/auth/me), query client
  features/
    guard/        GuardDashboard, CandidateCard, StatusChip, TerminatedBanner, ExtendButton, ExitDialog
    checkin/      CheckInForm, CameraCapture, PhotoPreview   (Module 03)
    interviewer/  PendingAcks, TodayList, History
    admin/        KpiTiles, InterviewTable, InterviewDrawer, NeedsReview, (users/rooms/settings/reports/audit pages)
    ack/          AckPage (public token page)               (Module 05)
  shared/     useLiveEvents, useServerClock, Countdown, api client (CSRF header), i18n-ready strings
```
Libraries: **TanStack Query** (cache + live patching), **React Router**, **MUI** (accessible components, tables, dialogs), **React Hook Form + Zod** (forms), **Recharts** (reports). PWA manifest so the guard can "install" the desk page full-screen on a tablet.

## 8. Edge cases

| Case | Behaviour |
|------|-----------|
| 40 candidates inside | Virtualised list / compact cards option; still sorted by urgency |
| Photo missing / failed to load | Placeholder avatar with initials; never breaks the card |
| Two guards press Extend together | One succeeds, other gets 409 → card refreshes showing "Extended (1/2)" |
| Guard presses Exit on a candidate someone else already exited | 200 idempotent; card disappears |
| Session expires while a Terminated alert is showing | Redirect to login; after login the alert shows again (it's derived from data) |
| Interviewer opens the email link on a phone with no session | Public Ack page works without login (unless `ack_requires_login`) |
| Browser tab in background throttles timers | Countdown recomputed from absolute time on every render, not by incrementing |
| Sound blocked by browser | Visual alert still shown; "Enable sound" prompt |

## 9. Acceptance criteria

1. Guard list shows photo, room, interviewer, countdown and colour-coded status for every active candidate, most urgent first.
2. Extend is disabled until acknowledged and shows the reason; enabled state matches server rules.
3. Terminated shows the red banner within 2 s and stays until exit.
4. Interviewer sees **only** own candidates (tested by API and UI).
5. Admin can filter by date range + interviewer + status and see correct counts.
6. All three dashboards are usable on a 10" tablet and a 6" phone; Lighthouse accessibility ≥ 90.

## 10. Tests

Component tests (Vitest + Testing Library) for chip colours, button enabling, countdown maths with fake timers. API contract tests for DTO shape and role filtering. E2E (Playwright): guard ↔ interviewer two-browser scenario with live updates; mobile viewport run; axe accessibility scan.

## 11. Effort

Backend (read APIs) ~4 d · Frontend Guard ~6 d · Interviewer ~3 d · Admin dashboard/table/drawer ~6 d · Tests ~4 d → **≈ 23 person-days** (Guard + Interviewer ≈ 13 in MVP, Admin ≈ 10 spread across Phase 1–2).
