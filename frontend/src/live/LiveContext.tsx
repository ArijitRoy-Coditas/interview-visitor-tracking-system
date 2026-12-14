import { createContext, useContext, useEffect, useMemo, useRef, type ReactNode } from 'react';
import type { LiveEvent } from './liveCache';
import { useLiveEvents, type LiveState } from './useLiveEvents';

type Handler = (e: LiveEvent) => void;
interface LiveCtx { state: LiveState; subscribe: (h: Handler) => () => void }

const Ctx = createContext<LiveCtx>({ state: 'connecting', subscribe: () => () => undefined });

/** Mounts the ONE EventSource of the tab (inside the authenticated shell) and lets screens listen to events. */
export function LiveProvider({ children }: { children: ReactNode }) {
  const handlers = useRef(new Set<Handler>());
  const { state } = useLiveEvents({ onEvent: (e) => handlers.current.forEach((h) => h(e)) });
  const subscribe = useMemo(() => (h: Handler) => { handlers.current.add(h); return () => { handlers.current.delete(h); }; }, []);
  const value = useMemo(() => ({ state, subscribe }), [state, subscribe]);
  return <Ctx.Provider value={value}>{children}</Ctx.Provider>;
}

export const useLiveState = (): LiveState => useContext(Ctx).state;

/** Listen to live events while the component is mounted, e.g. the guard's terminated sound. */
export function useLiveListener(handler: Handler): void {
  const { subscribe } = useContext(Ctx);
  const ref = useRef(handler);
  ref.current = handler;
  useEffect(() => subscribe((e) => ref.current(e)), [subscribe]);
}
