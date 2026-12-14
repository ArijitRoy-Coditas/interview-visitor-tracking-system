import { useSyncExternalStore } from 'react';

// Countdowns must not trust the tablet's clock. Every live payload carries `serverNow`; we keep
// offset = serverNow - Date.now() and compute "now" as Date.now() + offset.
let offsetMs = 0;
const listeners = new Set<() => void>();

export function updateServerClock(serverNowIso: string | undefined | null, clientNowMs = Date.now()): void {
  if (!serverNowIso) return;
  const server = Date.parse(serverNowIso);
  if (Number.isNaN(server)) return;
  const next = server - clientNowMs;
  if (next === offsetMs) return;
  offsetMs = next;
  listeners.forEach((l) => l());
}

export const serverOffsetMs = () => offsetMs;
export const serverNow = (clientNowMs = Date.now()) => clientNowMs + offsetMs;

/** Whole seconds until `deadlineIso` by the server's clock (negative = overdue). */
export function secondsUntil(deadlineIso: string | null | undefined, clientNowMs = Date.now()): number | null {
  if (!deadlineIso) return null;
  return Math.ceil((Date.parse(deadlineIso) - serverNow(clientNowMs)) / 1000);
}

/** Test helper. */
export function resetServerClock(): void { offsetMs = 0; listeners.forEach((l) => l()); }

export function useServerClock() {
  const offset = useSyncExternalStore((cb) => { listeners.add(cb); return () => { listeners.delete(cb); }; }, serverOffsetMs, serverOffsetMs);
  return { offsetMs: offset, now: () => Date.now() + offset, secondsUntil: (deadline: string | null | undefined) => secondsUntil(deadline) };
}
