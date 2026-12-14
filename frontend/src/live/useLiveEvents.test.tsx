import { act, renderHook } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import { backoff, OFFLINE_AFTER_MS, POLL_MS, useLiveEvents } from './useLiveEvents';
import { patchCardList } from './liveCache';
import { resetServerClock, secondsUntil, serverOffsetMs, updateServerClock } from './serverClock';

class FakeES {
  static all: FakeES[] = [];
  static CLOSED = 2; static CONNECTING = 0; static OPEN = 1;
  readyState = 0;
  onopen: (() => void) | null = null;
  onerror: (() => void) | null = null;
  listeners = new Map<string, ((e: MessageEvent) => void)[]>();
  closed = false;
  constructor(public url: string) { FakeES.all.push(this); }
  addEventListener(t: string, fn: (e: MessageEvent) => void) { this.listeners.set(t, [...(this.listeners.get(t) ?? []), fn]); }
  close() { this.closed = true; this.readyState = 2; }
  open() { this.readyState = 1; this.onopen?.(); }
  fail(fatal: boolean) { this.readyState = fatal ? 2 : 0; this.onerror?.(); }
  emit(type: string, data: unknown, id = '1') { (this.listeners.get(type) ?? []).forEach((f) => f({ data: JSON.stringify(data), lastEventId: id } as MessageEvent)); }
}

const card = (over: object = {}) => ({ id: 'a', version: 1, status: 'IN_INTERVIEW', serverNow: new Date().toISOString(), ...over });

function setup() {
  const qc = new QueryClient();
  const invalidate = vi.spyOn(qc, 'invalidateQueries');
  const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
  const onEvent = vi.fn();
  const hook = renderHook(() => useLiveEvents({ onEvent }), { wrapper });
  return { qc, invalidate, onEvent, ...hook, es: () => FakeES.all[FakeES.all.length - 1] };
}

beforeEach(() => {
  vi.useFakeTimers();
  FakeES.all = [];
  (globalThis as any).EventSource = FakeES;
  resetServerClock();
});
afterEach(() => { vi.useRealTimers(); });

describe('useLiveEvents', () => {
  it('connects to the cookie-authenticated stream and reports live', () => {
    const t = setup();
    expect(t.es().url).toBe('/api/events/stream');
    expect(t.result.current.state).toBe('connecting');
    act(() => t.es().open());
    expect(t.result.current.state).toBe('live');
  });

  it('patches a known card in a snapshot list and tells the caller', () => {
    const t = setup();
    t.qc.setQueryData(['live', 'guard'], [card({ status: 'IN_INTERVIEW' })]);
    act(() => { t.es().open(); t.es().emit('interview.updated', card({ version: 2, status: 'OVERTIME' })); });
    expect((t.qc.getQueryData(['live', 'guard']) as any[])[0].status).toBe('OVERTIME');
    expect(t.onEvent).toHaveBeenCalledWith(expect.objectContaining({ type: 'interview.updated' }));
  });

  it('ignores a stale event (older version)', () => {
    const t = setup();
    t.qc.setQueryData(['live', 'guard'], [card({ version: 5, status: 'EXTENDED' })]);
    act(() => { t.es().open(); t.es().emit('interview.updated', card({ version: 4, status: 'OVERTIME' })); });
    expect((t.qc.getQueryData(['live', 'guard']) as any[])[0].status).toBe('EXTENDED');
  });

  it('an unknown card (new check-in) reloads the snapshot instead of guessing', () => {
    const t = setup();
    t.qc.setQueryData(['live', 'guard'], []);
    act(() => { t.es().open(); t.es().emit('interview.created', card({ id: 'new' })); });
    expect(t.invalidate).toHaveBeenCalledWith({ queryKey: ['live'] });
  });

  it('resync reloads the snapshot', () => {
    const t = setup();
    act(() => { t.es().open(); t.es().emit('resync', { message: 'x' }); });
    expect(t.invalidate).toHaveBeenCalledWith({ queryKey: ['live'] });
  });

  it('reloads after a reconnect, but not on the very first connect', () => {
    const t = setup();
    act(() => t.es().open());
    expect(t.invalidate).not.toHaveBeenCalled();
    act(() => { t.es().fail(false); t.es().open(); });
    expect(t.invalidate).toHaveBeenCalledTimes(1);
  });

  it('reloads when the tab becomes visible again', () => {
    const t = setup();
    act(() => t.es().open());
    act(() => { document.dispatchEvent(new Event('visibilitychange')); });
    expect(t.invalidate).toHaveBeenCalledTimes(1);
  });

  it('when the browser gives up, retries with exponential backoff', () => {
    const t = setup();
    act(() => t.es().fail(true));
    expect(FakeES.all).toHaveLength(1);
    act(() => { vi.advanceTimersByTime(999); });
    expect(FakeES.all).toHaveLength(1);
    act(() => { vi.advanceTimersByTime(1); });
    expect(FakeES.all).toHaveLength(2);
    act(() => t.es().fail(true));
    act(() => { vi.advanceTimersByTime(1999); });
    expect(FakeES.all).toHaveLength(2);
    act(() => { vi.advanceTimersByTime(1); });
    expect(FakeES.all).toHaveLength(3);
    expect([0, 1, 2, 3, 4, 5, 6, 7].map(backoff)).toEqual([1000, 2000, 4000, 8000, 16000, 30000, 30000, 30000]);
  });

  it('after 30 s without a connection: shows offline and polls every 15 s; polling stops when back', () => {
    const t = setup();
    act(() => t.es().fail(true));
    act(() => { vi.advanceTimersByTime(OFFLINE_AFTER_MS); });
    expect(t.result.current.state).toBe('offline');
    t.invalidate.mockClear();
    act(() => { vi.advanceTimersByTime(POLL_MS * 2); });
    expect(t.invalidate).toHaveBeenCalledTimes(2);
    act(() => t.es().open());
    expect(t.result.current.state).toBe('live');
    t.invalidate.mockClear();
    act(() => { vi.advanceTimersByTime(POLL_MS * 2); });
    expect(t.invalidate).not.toHaveBeenCalled();
  });

  it('events feed the server clock offset', () => {
    const t = setup();
    act(() => { t.es().open(); t.es().emit('interview.updated', card({ serverNow: new Date(Date.now() + 120_000).toISOString() })); });
    expect(Math.abs(serverOffsetMs() - 120_000)).toBeLessThan(50);
  });

  it('closes the stream on unmount', () => {
    const t = setup();
    const es = t.es();
    t.unmount();
    expect(es.closed).toBe(true);
  });
});

describe('server clock', () => {
  it('countdown uses the server clock, not a wrong tablet clock', () => {
    const tablet = Date.parse('2026-01-05T10:00:00Z'); // tablet is 5 minutes slow
    expect(secondsUntil('2026-01-05T10:10:00Z', tablet)).toBe(600);   // before any server time is known
    updateServerClock('2026-01-05T10:05:00Z', tablet);                 // server says it is 10:05
    expect(secondsUntil('2026-01-05T10:10:00Z', tablet)).toBe(300);   // really 5 minutes left
    expect(secondsUntil('2026-01-05T10:04:00Z', tablet)).toBe(-60);   // overdue is negative
    expect(secondsUntil(null, tablet)).toBeNull();
  });

  it('ignores a missing or unparsable serverNow', () => {
    updateServerClock(undefined);
    updateServerClock('garbage');
    expect(serverOffsetMs()).toBe(0);
  });
});

describe('patchCardList', () => {
  it('replaces a known card and flags an unknown one', () => {
    expect(patchCardList([{ id: 'a', version: 1 }], { id: 'a', version: 2 }).list[0].version).toBe(2);
    expect(patchCardList([{ id: 'a', version: 1 }], { id: 'b', version: 1 }).unknown).toBe(true);
  });
});
