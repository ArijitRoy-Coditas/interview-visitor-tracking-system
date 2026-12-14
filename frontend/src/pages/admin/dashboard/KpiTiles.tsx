import { Link as RouterLink } from 'react-router-dom';
import { Box, ButtonBase, CircularProgress, Paper, Typography } from '@mui/material';
import BlockIcon from '@mui/icons-material/Block';
import HourglassTopIcon from '@mui/icons-material/HourglassTop';
import MailOutlineIcon from '@mui/icons-material/MailOutline';
import NotificationsActiveIcon from '@mui/icons-material/NotificationsActive';
import { useQuery } from '@tanstack/react-query';
import { api } from '../../../api';
import ErrorNote from '../../../components/ErrorNote';
import { todayIn } from '../../../format';
import { ACTIVE_STATUSES } from './adminFilters';
import type { Kpis } from './adminTypes';

/** Starts with 'live': reloaded on resync / reconnect / polling like every snapshot (the page also reloads it on events). */
export const KPI_KEY = ['live', 'admin', 'kpis'] as const;

interface Tile { id: string; label: string; value: number; to: string; tone?: 'warning' | 'error'; icon?: React.ReactNode }

/** Live counters. A tile that needs attention is marked with an icon and a thick border, never by colour alone; each links to the matching view. */
export default function KpiTiles({ timeZone }: { timeZone?: string }) {
  const kpis = useQuery({ queryKey: KPI_KEY, queryFn: () => api<Kpis>('GET', '/api/admin/dashboard') });
  if (kpis.isError) return <ErrorNote error={kpis.error} onRetry={() => void kpis.refetch()} />;
  if (!kpis.data) return <Box role="status" sx={{ p: 2 }}><CircularProgress size={24} aria-label="Loading figures" /></Box>;
  const k = kpis.data;
  const today = todayIn(timeZone);
  const tiles: Tile[] = [
    { id: 'inside', label: 'Inside now', value: k.insideNow, to: `/admin?status=${ACTIVE_STATUSES.join(',')}` },
    { id: 'overtime', label: 'In overtime', value: k.overtime, to: '/admin?status=OVERTIME', tone: 'warning', icon: <HourglassTopIcon fontSize="small" /> },
    { id: 'terminated', label: 'Terminated', value: k.terminated, to: '/admin?status=TERMINATED', tone: 'error', icon: <BlockIcon fontSize="small" /> },
    { id: 'today', label: 'Check-ins today', value: k.checkInsToday, to: `/admin?from=${today}&to=${today}` },
    { id: 'unack', label: 'Unacknowledged alerts', value: k.unacknowledgedAlerts, to: '/admin?status=OVERTIME', tone: 'warning', icon: <NotificationsActiveIcon fontSize="small" /> },
    { id: 'email', label: 'Emails failed (7 days)', value: k.emailsFailed, to: '/admin/emails?status=FAILED', tone: 'error', icon: <MailOutlineIcon fontSize="small" /> },
  ];
  return (
    <Box component="ul" aria-label="Key figures" sx={{ listStyle: 'none', m: 0, p: 0, display: 'grid', gap: 2, gridTemplateColumns: { xs: 'repeat(2, 1fr)', md: 'repeat(3, 1fr)', lg: 'repeat(6, 1fr)' } }}>
      {tiles.map((t) => {
        const attention = !!t.tone && t.value > 0;
        return (
          <Box component="li" key={t.id}>
            <Paper variant="outlined" sx={{ height: '100%', borderWidth: attention ? 3 : 1, borderColor: attention ? `${t.tone}.main` : 'divider' }}>
              <ButtonBase component={RouterLink} to={t.to} sx={{ display: 'block', width: '100%', height: '100%', p: 2, textAlign: 'left', minHeight: 48 }}>
                <Typography variant="body2" color="text.secondary" sx={{ display: 'flex', alignItems: 'center', gap: 0.5 }}>
                  {attention && t.icon}{t.label}
                </Typography>
                <Typography variant="h4" component="p" sx={{ fontWeight: 700, fontVariantNumeric: 'tabular-nums' }}>{t.value}</Typography>
              </ButtonBase>
            </Paper>
          </Box>
        );
      })}
    </Box>
  );
}
