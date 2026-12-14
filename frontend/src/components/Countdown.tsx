import { useEffect, useState } from 'react';
import { secondsUntil, useServerClock } from '../live/serverClock';

/** 75 -> "01:15", 3725 -> "1:02:05". */
export function formatClock(totalSeconds: number): string {
  const s = Math.max(0, Math.floor(totalSeconds));
  const h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60), sec = s % 60;
  const mm = String(m).padStart(2, '0'), ss = String(sec).padStart(2, '0');
  return h > 0 ? `${h}:${mm}:${ss}` : `${mm}:${ss}`;
}

/** "05:00 left" or "+03:12 over". Pure, so it can be tested without timers. */
export function countdownText(secondsLeft: number | null): string {
  if (secondsLeft === null) return '';
  return secondsLeft >= 0 ? `${formatClock(secondsLeft)} left` : `+${formatClock(-secondsLeft)} over`;
}

/** Counts to `deadlineAt` by the SERVER clock (offset from live events), ticking every second. */
export default function Countdown({ deadlineAt, frozen }: { deadlineAt: string | null | undefined; frozen?: boolean }) {
  useServerClock(); // re-render when the offset changes
  const [, tick] = useState(0);
  useEffect(() => {
    if (frozen) return;
    const t = setInterval(() => tick((n) => n + 1), 1000);
    return () => clearInterval(t);
  }, [frozen]);
  const left = secondsUntil(deadlineAt);
  // role=timer is not announced every second by screen readers; the visible text is enough.
  return <span role="timer" aria-live="off" style={{ fontVariantNumeric: 'tabular-nums' }}>{countdownText(left)}</span>;
}
