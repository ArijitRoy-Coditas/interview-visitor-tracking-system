import { useEffect, useRef, useState } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { LIVE_EVENT_TYPES, isCardEvent, patchCardList, type LiveCard, type LiveEvent, type LiveEventType } from './liveCache';
import { updateServerClock } from './serverClock';

export type LiveState = 'connecting' | 'live' | 'offline';

/** Query keys starting with this are "snapshots": always the truth, reloaded on resync / reconnect / tab visible / polling. */
export const SNAPSHOT_ROOT = 'live';

export const BACKOFF_START_MS = 1000, BACKOFF_MAX_MS = 30_000, OFFLINE_AFTER_MS = 30_000, POLL_MS = 15_000;
export const backoff = (attempt: number) => Math.min(BACKOFF_MAX_MS, BACKOFF_START_MS * 2 ** attempt);

interface Options {
  enabled?: boolean;
  /** Called for every event (e.g. Guard: sound + sticky banner on `interview.terminated`). */
  onEvent?: (e: LiveEvent) => void;
}

/**
 * One EventSource per logged-in tab. The browser reconnects by itself and sends Last-Event-ID; we only step in when it
 * gives up (readyState CLOSED, e.g. a 401 or a proxy error) and retry with 1s -> 30s backoff.
 * Snapshot queries (key ['live', ...]) are the truth: events patch the cache when they can, and any doubt reloads.
 * If the stream cannot connect for 30 s we show "offline" and poll the snapshots every 15 s.
 */
export function useLiveEvents({ enabled = true, onEvent }: Options = {}): { state: LiveState } {
  const qc = useQueryClient();
  const [state, setState] = useState<LiveState>('connecting');
  const onEventRef = useRef(onEvent);
  onEventRef.current = onEvent;

  useEffect(() => {
    if (!enabled) return;
    let es: EventSource | null = null;
    let disposed = false;
    let attempt = 0;
    let hadTrouble = false;
    let retryTimer: ReturnType<typeof setTimeout> | undefined;
    let offlineTimer: ReturnType<typeof setTimeout> | undefined;
    let pollTimer: ReturnType<typeof setInterval> | undefined;

    const reload = () => { void qc.invalidateQueries({ queryKey: [SNAPSHOT_ROOT] }); };
    const stopPolling = () => { if (pollTimer) { clearInterval(pollTimer); pollTimer = undefined; } };
    const armOfflineTimer = () => {
      if (offlineTimer) return;
      offlineTimer = setTimeout(() => {
        setState('offline');
        reload();
        if (!pollTimer) pollTimer = setInterval(reload, POLL_MS);
      }, OFFLINE_AFTER_MS);
    };
    const disarmOfflineTimer = () => { if (offlineTimer) { clearTimeout(offlineTimer); offlineTimer = undefined; } };

    const patch = (card: LiveCard) => {
      let needReload = false;
      qc.setQueriesData({ queryKey: [SNAPSHOT_ROOT] }, (old: unknown) => {
        if (!Array.isArray(old)) return old;
        const r = patchCardList(old as LiveCard[], card);
        if (r.unknown) needReload = true;
        return r.list;
      });
      if (needReload) reload();
    };

    const handle = (type: LiveEventType) => (ev: MessageEvent) => {
      let data: any;
      try { data = JSON.parse(ev.data); } catch { return; }
      updateServerClock(data?.serverNow);
      if (type === 'resync') reload();
      else if (isCardEvent(type)) patch(data as LiveCard);
      onEventRef.current?.({ type, id: (ev as MessageEvent).lastEventId, data });
    };

    const connect = () => {
      if (disposed) return;
      const source = new EventSource('/api/events/stream');
      es = source;
      source.onopen = () => {
        attempt = 0;
        disarmOfflineTimer();
        stopPolling();
        setState('live');
        if (hadTrouble) { hadTrouble = false; reload(); } // whatever happened meanwhile: the snapshot is the truth
      };
      source.onerror = () => {
        hadTrouble = true;
        setState((s) => (s === 'offline' ? s : 'connecting'));
        armOfflineTimer();
        if (source.readyState === EventSource.CLOSED) { // browser gave up: we retry with backoff
          source.close();
          if (!retryTimer) retryTimer = setTimeout(() => { retryTimer = undefined; connect(); }, backoff(attempt++));
        }
      };
      for (const t of LIVE_EVENT_TYPES) source.addEventListener(t, handle(t) as EventListener);
    };

    const onVisible = () => {
      if (document.visibilityState !== 'visible') return;
      reload();
      if (es && es.readyState === EventSource.CLOSED && !retryTimer) connect();
    };

    document.addEventListener('visibilitychange', onVisible);
    connect();
    return () => {
      disposed = true;
      document.removeEventListener('visibilitychange', onVisible);
      es?.close();
      if (retryTimer) clearTimeout(retryTimer);
      disarmOfflineTimer();
      stopPolling();
    };
  }, [enabled, qc]);

  return { state };
}
