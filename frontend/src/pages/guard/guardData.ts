import { useQuery } from '@tanstack/react-query';
import { api } from '../../api';

/** GET /api/settings/public (only what the UI needs). */
export interface PublicSettings {
  defaultInterviewMinutes: number;
  extensionMinutes: number;
  maxExtensions: number;
  companyTimezone: string;
  roomDoubleBooking: 'WARN' | 'BLOCK' | string;
  retentionDays: number;
  reminderIntervalSeconds: number;
  maxReminders: number;
}

export interface Lookup { id: string; name: string }
export interface RoomLookup extends Lookup { locationNote: string; active: boolean; occupiedBy: number }

// NOTE: these keys deliberately do NOT start with 'live' (that root is reserved for card snapshots).
export const usePublicSettings = () =>
  useQuery({ queryKey: ['settings', 'public'], queryFn: () => api<PublicSettings>('GET', '/api/settings/public'), staleTime: 5 * 60_000 });

/** "14:35" in the company time zone (falls back to the browser zone if the zone name is unknown). */
export function clockTime(iso: string | null | undefined, timeZone?: string): string {
  if (!iso) return '';
  const d = new Date(iso);
  const opts: Intl.DateTimeFormatOptions = { hour: '2-digit', minute: '2-digit', hour12: false };
  try { return d.toLocaleTimeString('en-GB', { ...opts, timeZone }); } catch { return d.toLocaleTimeString('en-GB', opts); }
}
