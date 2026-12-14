# Module 09 — Reports and Export

**Build order:** 9 · **Depends on:** 04, 05, 08 · **MVP:** no — Phase 2 (a basic CSV export can ship in MVP if HR needs it early)

## 1. Purpose

Let Admin/HR answer: *How long do interviews really take? How often do they run over? Who is slow to respond? Which rooms/interviewers are the busiest?* — and take the data out as CSV/Excel.

## 2. Scope

**In:** summary metrics, breakdowns, trend by day, filters, CSV and Excel export, export audit.
**Out:** scheduled/emailed reports, BI integration, custom report builder.

## 3. User stories

**Admin / HR**
- See average interview duration, overtime count and terminated count for a date range.
- Break the numbers down by interviewer, room, day, position.
- Export the filtered candidate list to CSV or Excel.
- Know how quickly interviewers acknowledge alerts.

*(Guards and interviewers have no report access; interviewers see their own history in Module 08.)*

## 4. Metric definitions (so numbers are unambiguous)

| Metric | Definition |
|--------|------------|
| Interviews | Count of interviews with `checked_in_at` in the range (company time zone) |
| **Average interview duration** | `avg(exited_at − checked_in_at)` over interviews that have exited **normally** (`exit_type = NORMAL`). Auto-closed, admin-forced and backdated exits are excluded and reported as a separate count so they don't distort the average. Also shown as median and p90. |
| **Overtime count** | Interviews with `overtime_started_at` not null (went past the first deadline at least once) · also as % of interviews |
| **Terminated count** | Interviews with `terminated_at` not null · also as % |
| Extension usage | Distribution of `extensions_used` (0 / 1 / 2) |
| Avg acknowledgement time | `avg(acknowledged_at − opened_at)` over acknowledged alerts |
| Unanswered alerts | Alerts with `exhausted_at` not null |
| Escalations | Alerts with `escalated_at` not null |
| Peak hours | Check-ins per hour of day |
| Needs-review | Auto-closed + admin-forced + backdated exits |

Each report shows its **date range, filters and time zone** and the definition on hover.

## 5. Functional requirements

| ID | Requirement |
|----|-------------|
| FR-RP-1 | Filters: date range (required, max 366 days), interviewer, room, status, position (text). |
| FR-RP-2 | Summary tiles + tables + simple charts (bar by interviewer, line by day). |
| FR-RP-3 | **Export** of the interview list as **CSV (UTF-8 with BOM for Excel)** and **XLSX**, using the same filters. Streamed (never built fully in memory). |
| FR-RP-4 | Export columns: ref, candidate name, position, interviewer, room, check-in, exit, duration (min), status at exit, extensions used, overtime started, terminated flag, ack time (s), exit type. Phone/email are **excluded by default**; Admin may tick "include contact details" (audited). **Photo and ID number are never exported.** |
| FR-RP-5 | **CSV-injection protection:** any text cell starting with `= + - @` or tab/CR is prefixed with `'`. |
| FR-RP-6 | Hard cap of **50,000 rows** per export in MVP, with a clear message to narrow the filter. |
| FR-RP-7 | Every export is audited (who, filters, row count, whether contact details included). |
| FR-RP-8 | Reports on purged candidates still work (stats remain; name shows "Purged"). |
| FR-RP-9 | Queries run on indexed columns and finish in < 3 s for a year of data (≈ 70k interviews). |

## 6. Data

No new tables for MVP — queries over `interviews`, `overtime_alerts`, `interview_extensions`, `candidates`, `rooms`, `users`. If slow later: a nightly `daily_interview_stats` rollup table (Phase 3).

## 7. API

| Method | Path | Role | Purpose |
|--------|------|------|---------|
| GET | `/api/admin/reports/summary` | ADMIN | Tiles: counts, averages, percentages |
| GET | `/api/admin/reports/by-interviewer` | ADMIN | Rows per interviewer |
| GET | `/api/admin/reports/by-room` | ADMIN | Rows per room |
| GET | `/api/admin/reports/by-day` | ADMIN | Time series |
| GET | `/api/admin/reports/response-times` | ADMIN | Acknowledgement stats |
| GET | `/api/admin/exports/interviews` | ADMIN | `?format=csv\|xlsx&includeContact=false&<filters>` → file download |

All take the same filter query parameters.

## 8. Low-level design (Java)

```
report/
  ReportFilter (record)         // validated: from, to, interviewerId, roomId, status, position
  ReportQueryService            // native SQL / jOOQ aggregates (percentile_cont for median/p90)
  dto/ SummaryDto, BreakdownRowDto, TimeSeriesPointDto
  ExportService                 // streams rows → writer; audits
  export/ CsvExportWriter (commons-csv), XlsxExportWriter (Apache POI SXSSFWorkbook, streaming)
  CsvSafe                       // injection guard
  ReportController, ExportController
```

## 9. Edge cases

| Case | Behaviour |
|------|-----------|
| Interviews still open in range | Excluded from duration averages; counted in totals; flagged "open" |
| Range crossing midnight/time-zone | Boundaries computed in `company_timezone` then converted to UTC |
| No data | Tiles show "—", not 0 minutes |
| Candidate purged | Name "Purged", contact blank |
| Huge export | 413-style message + suggestion; (Phase 3: async export with email link) |
| Excel opens CSV with wrong encoding | UTF-8 BOM added |
| Duplicate names | Ref column disambiguates |

## 10. Security & privacy

ADMIN only. Exports leave the system, so default is **minimal columns**; contact details need a deliberate tick and are audited. Downloads sent with `Content-Disposition: attachment` and `Cache-Control: no-store`.

## 11. Acceptance criteria

1. Numbers match a hand-calculated sample of 10 interviews with known times (golden dataset test).
2. Average duration excludes auto-closed/forced exits and says how many were excluded.
3. CSV opens correctly in Excel (accents intact); a cell `=HYPERLINK(...)` arrives as text.
4. Export respects filters and the row cap; audit entry created.
5. Interviewer/Guard get 403.

## 12. Tests

Unit: metric maths with fixtures, `CsvSafe`. Integration: seeded data through Testcontainers; export streaming memory test (50k rows within fixed heap); time-zone boundary tests.

## 13. Effort

Backend ~5 d · Frontend (report pages, charts, filters, download) ~4 d · Tests ~2 d → **≈ 11 person-days**.
