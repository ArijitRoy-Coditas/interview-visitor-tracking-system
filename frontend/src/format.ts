export function overBy(seconds: number): string {
  const s = Math.max(0, Math.round(seconds));
  if (s < 60) return `${s} s`;
  const m = Math.floor(s / 60);
  return m < 60 ? `${m} min ${s % 60 ? (s % 60) + ' s' : ''}`.trim() : `${Math.floor(m / 60)} h ${m % 60} min`;
}

function parts(iso: string, timeZone?: string): Record<string, string> {
  const opts: Intl.DateTimeFormatOptions = { day: '2-digit', month: 'short', year: 'numeric', hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23' };
  let f: Intl.DateTimeFormat;
  try { f = new Intl.DateTimeFormat('en-GB', { ...opts, timeZone }); } catch { f = new Intl.DateTimeFormat('en-GB', opts); } // unknown zone name: browser zone
  return Object.fromEntries(f.formatToParts(new Date(iso)).map((p) => [p.type, p.value]));
}

/** "14 Dec 14:05" (24-hour clock, company time zone). `{ seconds: true }` adds ":09", `{ year: true }` adds the year. */
export function dateTime(iso: string | null | undefined, timeZone?: string, o: { seconds?: boolean; year?: boolean } = {}): string {
  if (!iso) return '';
  const p = parts(iso, timeZone);
  return `${p.day} ${p.month}${o.year ? ' ' + p.year : ''} ${p.hour}:${p.minute}${o.seconds ? ':' + p.second : ''}`;
}

/** Today's date as YYYY-MM-DD in the company time zone (what the date filters use). */
export function todayIn(timeZone?: string, now: Date = new Date()): string {
  const opts = { year: 'numeric', month: '2-digit', day: '2-digit' } as const;
  try { return new Intl.DateTimeFormat('en-CA', { ...opts, timeZone }).format(now); } catch { return new Intl.DateTimeFormat('en-CA', opts).format(now); }
}

export const initials = (name: string): string => name.split(/\s+/).filter(Boolean).slice(0, 2).map((p) => p[0]?.toUpperCase()).join('');
