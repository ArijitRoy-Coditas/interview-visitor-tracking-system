/** Mirror of the Module 09 API (docs/api-reference.md). Durations are seconds; a missing number means "no data" and is shown as a dash. */
export interface Stats {
  interviews: number; open: number; exited: number; normalExits: number; excluded: number;
  avgDurationSeconds?: number; medianDurationSeconds?: number; p90DurationSeconds?: number;
  overtime: number; overtimePct?: number; terminated: number; terminatedPct?: number;
  alerts: number; acknowledged: number; unanswered: number; escalations: number; avgAckSeconds?: number;
}
export interface Range { from: string; to: string; timeZone: string; days: number }
export interface Summary { range: Range; stats: Stats; extensionUsage: { extensions: number; interviews: number }[]; peakHours: number[] }
export interface BreakdownRow { id?: string; label: string; stats: Stats }
export interface Breakdown { range: Range; dimension: string; rows: BreakdownRow[] }
export interface DayPoint { date: string; stats: Stats }
export interface TimeSeries { range: Range; points: DayPoint[] }
export interface ResponseTimes {
  range: Range; alerts: number; acknowledged: number; unanswered: number; escalations: number;
  avgSeconds?: number; medianSeconds?: number; p90Seconds?: number; byEmailLink: number; byDashboard: number; byAdminOnBehalf: number;
}
