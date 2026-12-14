// multipart/form-data counterpart of api(): same cookie session + CSRF double-submit, but NO manual Content-Type
// (the browser must set it with the multipart boundary). Throws ApiError like api() does.
import { ApiError } from './api';

/** An ApiError that also carries the server's per-field messages (`fields`, VALIDATION_FAILED). */
export class ApiFormError extends ApiError {
  constructor(status: number, code: string, message: string, fields: Record<string, string> = {}) { super(status, code, message, fields); }
}

function cookie(name: string): string {
  const m = document.cookie.split('; ').find((c) => c.startsWith(name + '='));
  return m ? decodeURIComponent(m.slice(name.length + 1)) : '';
}

export async function apiForm<T>(path: string, form: FormData, method = 'POST'): Promise<T> {
  if (!cookie('XSRF-TOKEN')) await fetch('/api/auth/me', { credentials: 'include' }); // makes the server set the cookie
  const headers: Record<string, string> = { Accept: 'application/json', 'X-XSRF-TOKEN': cookie('XSRF-TOKEN') };
  const res = await fetch(path, { method, headers, credentials: 'include', body: form });
  const text = await res.text();
  let data: { code?: string; message?: string; fields?: Record<string, string> } | null = null;
  try { data = text ? JSON.parse(text) : null; } catch { data = null; } // e.g. an HTML error page from a proxy
  if (!res.ok) throw new ApiFormError(res.status, data?.code ?? 'ERROR', data?.message ?? (res.statusText || 'Request failed'), data?.fields ?? {});
  return data as T;
}
