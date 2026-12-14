import type { InterviewCard, InterviewStatus } from '../../types';

/** Same urgency order as the server (DashboardController): Terminated, Overtime, Extended, everything else. */
export function urgency(status: InterviewStatus): number {
  switch (status) {
    case 'TERMINATED': return 0;
    case 'OVERTIME': return 1;
    case 'EXTENDED': return 2;
    default: return 3;
  }
}

/** Guard view: EXITED cards are hidden (live patches keep them in the cache) and the rest is re-sorted by urgency, then least time left. */
export function visibleGuardCards(cards: readonly InterviewCard[]): InterviewCard[] {
  return cards
    .filter((c) => c.status !== 'EXITED')
    .sort((a, b) => urgency(a.status) - urgency(b.status) || Date.parse(a.deadlineAt) - Date.parse(b.deadlineAt) || a.id.localeCompare(b.id));
}

export interface GuardCounters { inside: number; overtime: number; terminated: number }

export function guardCounters(visible: readonly InterviewCard[]): GuardCounters {
  return {
    inside: visible.length,
    overtime: visible.filter((c) => c.status === 'OVERTIME').length,
    terminated: visible.filter((c) => c.status === 'TERMINATED').length,
  };
}

export const SNAPSHOT_KEY = ['live', 'guard', 'interviews'] as const;
