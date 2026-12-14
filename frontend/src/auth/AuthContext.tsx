import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { api, ApiError } from '../api';
import type { Me, Role } from '../types';

interface AuthState {
  /** undefined while the first /api/auth/me call is running, null when nobody is logged in. */
  user: Me | null | undefined;
  login: (email: string, password: string) => Promise<Me>;
  logout: () => Promise<void>;
  /** Replace the cached user (e.g. after a password change). */
  setUser: (u: Me | null) => void;
}

const Ctx = createContext<AuthState | null>(null);

export const roleHome = (role: Role): string => (role === 'GUARD' ? '/guard' : role === 'INTERVIEWER' ? '/interviewer' : '/admin');

export function AuthProvider({ children }: { children: ReactNode }) {
  const qc = useQueryClient();
  const [user, setUser] = useState<Me | null | undefined>(undefined);

  useEffect(() => {
    let alive = true;
    api<Me>('GET', '/api/auth/me').then((u) => alive && setUser(u)).catch((e) => {
      if (alive) setUser(null);
      if (!(e instanceof ApiError)) console.error(e);
    });
    return () => { alive = false; };
  }, []);

  const login = useCallback(async (email: string, password: string) => {
    const me = await api<Me>('POST', '/api/auth/login', { email, password });
    qc.clear();
    setUser(me);
    return me;
  }, [qc]);

  const logout = useCallback(async () => {
    try { await api('POST', '/api/auth/logout'); } finally {
      qc.clear();
      setUser(null);
    }
  }, [qc]);

  const value = useMemo(() => ({ user, login, logout, setUser }), [user, login, logout]);
  return <Ctx.Provider value={value}>{children}</Ctx.Provider>;
}

export function useAuth(): AuthState {
  const v = useContext(Ctx);
  if (!v) throw new Error('useAuth must be used inside <AuthProvider>');
  return v;
}

/** Only follow same-site relative paths from ?next= (no open redirect). */
export function safeNext(next: string | null): string | null {
  return next && next.startsWith('/') && !next.startsWith('//') && !next.startsWith('/\\') ? next : null;
}
