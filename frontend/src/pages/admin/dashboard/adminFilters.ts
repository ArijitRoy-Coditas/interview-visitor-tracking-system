import type { InterviewStatus } from '../../../types';

/** The interview table's state lives in the URL, so a filtered view can be bookmarked or shared (FR-DB-4). */
export const FILTER_KEYS = ['from', 'to', 'interviewerId', 'roomId', 'status', 'q'] as const;
export type FilterKey = (typeof FILTER_KEYS)[number];

export const SORT_FIELDS = ['checkedInAt', 'ref', 'candidate', 'interviewer', 'room', 'status'] as const;
export type SortField = (typeof SORT_FIELDS)[number];
export type SortDir = 'asc' | 'desc';
export interface Sort { field: SortField; dir: SortDir }

export const DEFAULT_SORT: Sort = { field: 'checkedInAt', dir: 'desc' };
export const PAGE_SIZE = 25;
export const ALL_STATUSES: InterviewStatus[] = ['CHECKED_IN', 'IN_INTERVIEW', 'OVERTIME', 'EXTENDED', 'TERMINATED', 'EXITED'];
export const ACTIVE_STATUSES: InterviewStatus[] = ALL_STATUSES.filter((s) => s !== 'EXITED');
export const REVIEW_DAYS = [7, 14, 30, 90] as const;

export function readSort(params: URLSearchParams): Sort {
  const [field, dir] = (params.get('sort') ?? '').split(',');
  if (!(SORT_FIELDS as readonly string[]).includes(field)) return DEFAULT_SORT;
  return { field: field as SortField, dir: dir === 'asc' ? 'asc' : 'desc' };
}

/** Click on a column header: same column flips the direction, a new one starts ascending (the date column starts newest first). */
export function nextSort(current: Sort, field: SortField): Sort {
  if (current.field === field) return { field, dir: current.dir === 'asc' ? 'desc' : 'asc' };
  return { field, dir: field === 'checkedInAt' ? 'desc' : 'asc' };
}

export const readPage = (params: URLSearchParams): number => Math.max(0, Math.floor(Number(params.get('page') ?? '0')) || 0);

export function readStatuses(params: URLSearchParams): string[] {
  return (params.get('status') ?? '').split(',').map((s) => s.trim()).filter(Boolean);
}

/** The filter part of the URL (no page, no sort), as sent to the API. */
export function filterQuery(params: URLSearchParams): URLSearchParams {
  const out = new URLSearchParams();
  for (const k of FILTER_KEYS) { const v = params.get(k)?.trim(); if (v) out.set(k, v); }
  return out;
}

/** Full API query for GET /api/admin/interviews. */
export function tableQuery(params: URLSearchParams): URLSearchParams {
  const q = filterQuery(params);
  const sort = readSort(params);
  q.set('sort', `${sort.field},${sort.dir}`);
  q.set('page', String(readPage(params)));
  q.set('size', String(PAGE_SIZE));
  return q;
}

export function rangeError(params: URLSearchParams): string {
  const from = params.get('from'), to = params.get('to');
  return from && to && from > to ? 'The "from" date must not be after the "to" date.' : '';
}

/** Changes some URL parameters; any change except paging goes back to page 1. Empty values are removed. */
export function withParams(params: URLSearchParams, changes: Record<string, string>): URLSearchParams {
  const n = new URLSearchParams(params);
  for (const [k, v] of Object.entries(changes)) { if (v) n.set(k, v); else n.delete(k); }
  if (!('page' in changes)) n.delete('page');
  return n;
}
