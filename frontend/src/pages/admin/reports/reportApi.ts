import { ApiError } from '../../../api';

export type ExportFormat = 'csv' | 'xlsx';

function fileName(res: Response, fallback: string): string {
  const m = /filename="?([^";]+)"?/i.exec(res.headers.get('Content-Disposition') ?? '');
  return m ? m[1] : fallback;
}

/**
 * Downloads an export through fetch instead of a plain link, so a refusal (too many rows, bad range) arrives as a readable
 * message in the page and not as a JSON file in the browser's download bar. Returns the number of rows the server announced.
 */
export async function downloadExport(format: ExportFormat, filters: URLSearchParams, includeContact: boolean): Promise<number | null> {
  const q = new URLSearchParams(filters);
  q.set('format', format);
  q.set('includeContact', String(includeContact));
  const res = await fetch(`/api/admin/exports/interviews?${q}`, { credentials: 'include' });
  if (!res.ok) {
    let body: { code?: string; message?: string } | null = null;
    try { body = await res.json(); } catch { body = null; }
    throw new ApiError(res.status, body?.code ?? 'ERROR', body?.message ?? (res.statusText || 'The export failed.'));
  }
  const blob = await res.blob();
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = fileName(res, `interviews.${format}`);
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
  const rows = Number(res.headers.get('X-Export-Rows'));
  return Number.isFinite(rows) && res.headers.has('X-Export-Rows') ? rows : null;
}
