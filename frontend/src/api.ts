// Small fetch wrapper: cookie session + CSRF header (double-submit cookie "XSRF-TOKEN").
export class ApiError extends Error {
  constructor(public status: number, public code: string, message: string) { super(message); }
}

function cookie(name: string): string {
  const m = document.cookie.split('; ').find((c) => c.startsWith(name + '='));
  return m ? decodeURIComponent(m.slice(name.length + 1)) : '';
}

export async function api<T>(method: string, path: string, body?: unknown): Promise<T> {
  const headers: Record<string, string> = { Accept: 'application/json' };
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  if (method !== 'GET') {
    if (!cookie('XSRF-TOKEN')) await fetch('/api/auth/me', { credentials: 'include' }); // makes the server set the cookie
    headers['X-XSRF-TOKEN'] = cookie('XSRF-TOKEN');
  }
  const res = await fetch(path, { method, headers, credentials: 'include', body: body === undefined ? undefined : JSON.stringify(body) });
  const text = await res.text();
  const data = text ? JSON.parse(text) : null;
  if (!res.ok) throw new ApiError(res.status, data?.code ?? 'ERROR', data?.message ?? res.statusText);
  return data as T;
}
