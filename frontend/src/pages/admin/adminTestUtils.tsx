import type { ReactElement } from 'react';
import { render } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router-dom';

export interface Call { method: string; url: string; path: string; body: unknown }
type Reply = unknown | { __status: number; body: unknown };
export const fail = (status: number, code: string, message: string): Reply => ({ __status: status, body: { status, code, message } });

/** Stubs globalThis.fetch. Handlers are keyed "METHOD /path" (query string ignored); every request is recorded. */
export function mockFetch(handlers: Record<string, (call: Call) => Reply>) {
  const calls: Call[] = [];
  globalThis.fetch = vi.fn(async (url: string, init?: RequestInit) => {
    const method = init?.method ?? 'GET';
    const path = String(url).split('?')[0];
    const call: Call = { method, url: String(url), path, body: init?.body ? JSON.parse(String(init.body)) : undefined };
    calls.push(call);
    const h = handlers[`${method} ${path}`];
    if (!h) return new Response(JSON.stringify({ status: 404, code: 'NOT_FOUND', message: 'Not found.' }), { status: 404 });
    const r = h(call) as { __status?: number; body?: unknown };
    if (r && typeof r === 'object' && '__status' in r) return new Response(JSON.stringify(r.body), { status: r.__status });
    return new Response(JSON.stringify(r ?? {}), { status: 200 });
  }) as unknown as typeof fetch;
  return calls;
}

export function renderAdmin(ui: ReactElement, initialEntry = '/') {
  document.cookie = 'XSRF-TOKEN=abc';
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, gcTime: 0 }, mutations: { retry: false } } });
  return render(<QueryClientProvider client={client}><MemoryRouter initialEntries={[initialEntry]}>{ui}</MemoryRouter></QueryClientProvider>);
}
