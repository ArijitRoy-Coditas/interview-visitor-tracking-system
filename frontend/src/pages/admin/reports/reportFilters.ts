import { overBy, todayIn } from '../../../format';

/** The report filters live in the URL (like the dashboard's), so a report can be bookmarked or sent to a colleague. */
export const FILTER_KEYS = ['from', 'to', 'interviewerId', 'roomId', 'status', 'position'] as const;
export const MAX_DAYS = 366;           // FR-RP-1
export const EXPORT_MAX_ROWS = 50_000; // FR-RP-6
export const DEFAULT_DAYS = 30;

/** Date arithmetic on YYYY-MM-DD strings (UTC, so daylight-saving shifts cannot move the result). */
export function addDays(iso: string, n: number): string {
  const d = new Date(`${iso}T00:00:00Z`);
  d.setUTCDate(d.getUTCDate() + n);
  return d.toISOString().slice(0, 10);
}

export const daysBetween = (from: string, to: string): number => Math.round((Date.parse(`${to}T00:00:00Z`) - Date.parse(`${from}T00:00:00Z`)) / 86_400_000) + 1;

/** Last 30 days including today, in the company time zone. */
export function defaultRange(timeZone?: string, now: Date = new Date()): { from: string; to: string } {
  const to = todayIn(timeZone, now);
  return { from: addDays(to, -(DEFAULT_DAYS - 1)), to };
}

/** The filters as the API will see them: what is in the URL, with the date range defaulted. */
export function effectiveFilters(params: URLSearchParams, timeZone?: string): Record<string, string> {
  const def = defaultRange(timeZone);
  const out: Record<string, string> = { from: params.get('from') || def.from, to: params.get('to') || def.to };
  for (const k of FILTER_KEYS) {
    if (k === 'from' || k === 'to') continue;
    const v = params.get(k)?.trim();
    if (v) out[k] = v;
  }
  return out;
}

/** Why the range cannot be used ('' when it is fine). The same three rules as the server. */
export function rangeProblem(from: string, to: string): string {
  if (!from || !to) return 'Choose a from and a to date.';
  if (from > to) return 'The "from" date must not be after the "to" date.';
  if (daysBetween(from, to) > MAX_DAYS) return `A report can cover at most ${MAX_DAYS} days.`;
  return '';
}

export function reportQuery(filters: Record<string, string>): URLSearchParams {
  const q = new URLSearchParams();
  for (const k of FILTER_KEYS) if (filters[k]) q.set(k, filters[k]);
  return q;
}

export function withParams(params: URLSearchParams, changes: Record<string, string>): URLSearchParams {
  const n = new URLSearchParams(params);
  for (const [k, v] of Object.entries(changes)) { if (v) n.set(k, v); else n.delete(k); }
  return n;
}

// ---- number formatting: "no data" is a dash, never 0 ----

export const dash = '—';
export const fmtSeconds = (s: number | undefined | null): string => (s === undefined || s === null ? dash : overBy(s));
/** Interview durations read better in minutes with a decimal: "43.3 min". */
export const fmtMinutes = (s: number | undefined | null): string => (s === undefined || s === null ? dash : `${(Math.round(s / 6) / 10).toLocaleString('en-GB', { minimumFractionDigits: 1 })} min`);
export const fmtPct = (p: number | undefined | null): string => (p === undefined || p === null ? dash : `${p.toLocaleString('en-GB', { minimumFractionDigits: 1 })}%`);
export const fmtCount = (n: number | undefined | null): string => (n === undefined || n === null ? dash : n.toLocaleString('en-GB'));
