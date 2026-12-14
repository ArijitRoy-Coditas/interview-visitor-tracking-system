import type { InterviewCard } from '../types';

/** What the server streams: the dashboard card plus the fields a live update needs. */
export type LiveCard = InterviewCard & {
  version: number;
  serverNow: string;
  interviewerId: string;
  deadlineAt: string | null;
  exitedAt: string | null;
};

export const LIVE_EVENT_TYPES = [
  'interview.created', 'interview.updated', 'interview.exited', 'interview.terminated',
  'alert.opened', 'alert.reminder', 'alert.escalated', 'alert.exhausted', 'alert.acknowledged',
  'email.failed', 'resync',
] as const;
export type LiveEventType = (typeof LIVE_EVENT_TYPES)[number];

export interface LiveEvent { type: LiveEventType; id: string; data: any }

export const isCardEvent = (t: LiveEventType) => t.startsWith('interview.') || t.startsWith('alert.');

/**
 * Applies one card to a list of cards. A stale event (older `version`) is ignored. A card the list does not know yet
 * (e.g. a new check-in) returns `unknown: true`: the caller reloads the snapshot instead of guessing where it goes.
 */
export function patchCardList<T extends { id: string; version?: number }>(list: T[], card: T): { list: T[]; unknown: boolean } {
  const i = list.findIndex((c) => c.id === card.id);
  if (i < 0) return { list, unknown: true };
  const old = list[i];
  if (old.version !== undefined && card.version !== undefined && card.version < old.version) return { list, unknown: false };
  const next = list.slice();
  next[i] = { ...old, ...card };
  return { list: next, unknown: false };
}
