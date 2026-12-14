import { Link as RouterLink } from 'react-router-dom';
import { useIsFetching, useQuery, useQueryClient } from '@tanstack/react-query';
import { Alert, Box, Button, Chip, CircularProgress, Link, Paper, Stack, Typography } from '@mui/material';
import CheckCircleIcon from '@mui/icons-material/CheckCircle';
import ErrorIcon from '@mui/icons-material/Error';
import HelpOutlineIcon from '@mui/icons-material/HelpOutline';
import RefreshIcon from '@mui/icons-material/Refresh';
import WarningAmberIcon from '@mui/icons-material/WarningAmber';
import { api } from '../../../api';
import ErrorNote from '../../../components/ErrorNote';
import { dateTime } from '../../../format';
import EmailStatusChip, { EMAIL_STATUSES } from '../EmailStatusChip';

interface Timers {
  scheduler: string;
  pending: Record<string, number>;
  overdue: Record<string, number>;
  lastReconcile?: { at: string; deadlines: number; reminders: number; autoStarts: number; recreated: number } | null;
}
interface Health { status: string; components?: Record<string, { status: string }> }

export const REFRESH_MS = 15_000;
const BTN = { minHeight: 44 };

const METRICS: { name: string; label: string }[] = [
  { name: 'alerts_opened', label: 'Alerts opened' },
  { name: 'reminders_sent', label: 'Reminders sent' },
  { name: 'escalations', label: 'Escalations' },
  { name: 'alerts_exhausted', label: 'Alerts exhausted' },
  { name: 'handler_errors', label: 'Handler errors' },
  { name: 'timers_overdue_count', label: 'Overdue timers (now)' },
];
const PENDING_LABEL: Record<string, string> = { deadline: 'Deadline timers', reminder: 'Reminder timers', autostart: 'Auto-start timers' };
const OVERDUE_LABEL: Record<string, string> = { deadlines: 'Overdue deadlines', reminders: 'Overdue reminders' };

/** Actuator answers 503 with a readable body when DOWN, so this does not go through `api()` (which throws on !ok). */
async function loadHealth(): Promise<Health> {
  const res = await fetch('/actuator/health', { headers: { Accept: 'application/json' }, credentials: 'include' });
  let data: Health | null = null;
  try { data = await res.json(); } catch { data = null; }
  if (data && typeof data.status === 'string' && (res.ok || res.status === 503)) return data;
  throw new Error(res.status === 401 || res.status === 403 ? 'You are not allowed to read the health status.' : `The health check did not answer properly (HTTP ${res.status}).`);
}

async function loadMetrics(): Promise<Record<string, number | null>> {
  const results = await Promise.allSettled(METRICS.map((m) =>
    api<{ measurements?: { statistic: string; value: number }[] }>('GET', `/actuator/metrics/${m.name}`)));
  if (results.every((r) => r.status === 'rejected')) throw (results[0] as PromiseRejectedResult).reason;
  return Object.fromEntries(METRICS.map((m, i) => {
    const r = results[i];
    const v = r.status === 'fulfilled' ? (r.value.measurements?.find((x) => x.statistic === 'VALUE' || x.statistic === 'COUNT') ?? r.value.measurements?.[0])?.value : undefined;
    return [m.name, typeof v === 'number' ? v : null];
  }));
}

const keys = { health: ['admin-health', 'health'], timers: ['admin-health', 'timers'], metrics: ['admin-health', 'metrics'], emails: ['admin-health', 'emails'] };

export function StatusChip({ status }: { status: string }) {
  const up = status === 'UP';
  const down = status === 'DOWN' || status === 'OUT_OF_SERVICE';
  return (
    <Chip color={up ? 'success' : down ? 'error' : 'warning'} variant={up ? 'outlined' : 'filled'} label={status}
      icon={up ? <CheckCircleIcon /> : down ? <ErrorIcon /> : <HelpOutlineIcon />} />
  );
}

function Fact({ label, children }: { label: string; children: React.ReactNode }) {
  return <><dt>{label}</dt><dd>{children}</dd></>;
}
const DL = { m: 0, display: 'grid', gridTemplateColumns: 'max-content 1fr', columnGap: 3, rowGap: 0.75, '& dt': { fontWeight: 700 }, '& dd': { m: 0, wordBreak: 'break-word' } } as const;

function Panel({ id, title, children }: { id: string; title: string; children: React.ReactNode }) {
  return (
    <Paper component="section" aria-labelledby={id} variant="outlined" sx={{ p: 2, minWidth: 0 }}>
      <Typography id={id} variant="h6" component="h2" gutterBottom>{title}</Typography>
      {children}
    </Paper>
  );
}
const Loading = ({ what }: { what: string }) => <Box sx={{ p: 2, display: 'flex', justifyContent: 'center' }}><CircularProgress aria-label={`Loading ${what}`} /></Box>;

export default function SystemHealthPage() {
  const qc = useQueryClient();
  const opts = { refetchInterval: REFRESH_MS, retry: false } as const;
  const health = useQuery({ queryKey: keys.health, queryFn: loadHealth, ...opts });
  const timers = useQuery({ queryKey: keys.timers, queryFn: () => api<Timers>('GET', '/api/admin/system/timers'), ...opts });
  const metrics = useQuery({ queryKey: keys.metrics, queryFn: loadMetrics, ...opts });
  const emails = useQuery({ queryKey: keys.emails, queryFn: () => api<Record<string, number>>('GET', '/api/admin/emails/stats'), ...opts });
  const fetching = useIsFetching({ queryKey: ['admin-health'] }) > 0;
  const refresh = () => { void qc.invalidateQueries({ queryKey: ['admin-health'] }); };

  const h = health.data;
  const t = timers.data;
  const overdueTotal = t ? Object.values(t.overdue ?? {}).reduce((a, b) => a + b, 0) : 0;
  const failed = emails.data?.FAILED ?? 0;
  const newest = Math.max(health.dataUpdatedAt, timers.dataUpdatedAt, metrics.dataUpdatedAt, emails.dataUpdatedAt);

  return (
    <Stack spacing={3}>
      <Box sx={{ display: 'flex', gap: 2, flexWrap: 'wrap', alignItems: 'center', justifyContent: 'space-between' }}>
        <Typography variant="h4" component="h1">System health</Typography>
        <Box sx={{ display: 'flex', gap: 1.5, flexWrap: 'wrap', alignItems: 'center' }}>
          {newest > 0 && <Typography variant="body2" color="text.secondary">Updated {dateTime(new Date(newest).toISOString(), undefined, { seconds: true })}, refreshes every {REFRESH_MS / 1000} s</Typography>}
          <Button variant="outlined" startIcon={<RefreshIcon />} onClick={refresh} sx={BTN} aria-busy={fetching}>Refresh</Button>
        </Box>
      </Box>

      <Panel id="hl-overall" title="Overall status">
        {health.isPending && <Loading what="health" />}
        {health.isError && <ErrorNote error={health.error} onRetry={() => health.refetch()} />}
        {h && (
          <Stack spacing={1.5}>
            <Box sx={{ display: 'flex', gap: 1.5, alignItems: 'center', flexWrap: 'wrap' }} role="status">
              <StatusChip status={h.status} />
              <Typography>{h.status === 'UP' ? 'All checked components are working.' : 'At least one component is not working properly.'}</Typography>
            </Box>
            {h.components && Object.keys(h.components).length > 0 ? (
              <Box component="dl" aria-label="Component statuses" sx={DL}>
                {Object.entries(h.components).map(([name, c]) => <Fact key={name} label={name}><StatusChip status={c.status} /></Fact>)}
              </Box>
            ) : <Typography variant="body2" color="text.secondary">No component details were returned.</Typography>}
          </Stack>
        )}
      </Panel>

      <Panel id="hl-timers" title="Timers and scheduler">
        {timers.isPending && <Loading what="timers" />}
        {timers.isError && <ErrorNote error={timers.error} onRetry={() => timers.refetch()} />}
        {t && (
          <Stack spacing={2}>
            {overdueTotal > 0 && (
              <Alert severity="warning" icon={<WarningAmberIcon />}>
                {overdueTotal} timer{overdueTotal === 1 ? ' is' : 's are'} overdue: it should have fired already. The reconciler retries them every minute; if this number does not fall, check the scheduler and the server log.
              </Alert>
            )}
            <Box component="dl" sx={DL}>
              <Fact label="Scheduler"><StatusChip status={t.scheduler} /></Fact>
              {Object.entries(t.pending ?? {}).map(([k, v]) => <Fact key={k} label={PENDING_LABEL[k] ?? k}>{v} pending</Fact>)}
              {Object.entries(t.overdue ?? {}).map(([k, v]) => <Fact key={k} label={OVERDUE_LABEL[k] ?? k}>{v > 0 ? <b>{v} overdue</b> : '0'}</Fact>)}
              <Fact label="Last reconcile">
                {t.lastReconcile
                  ? <>{dateTime(t.lastReconcile.at, undefined, { seconds: true })} <Typography component="span" variant="body2" color="text.secondary">(repaired {t.lastReconcile.deadlines} deadline(s), {t.lastReconcile.reminders} reminder(s), {t.lastReconcile.autoStarts} auto-start(s), re-created {t.lastReconcile.recreated} trigger(s))</Typography></>
                  : 'Has not run yet'}
              </Fact>
            </Box>
          </Stack>
        )}
      </Panel>

      <Panel id="hl-metrics" title="Counters since the server started">
        {metrics.isPending && <Loading what="counters" />}
        {metrics.isError && <ErrorNote error={metrics.error} onRetry={() => metrics.refetch()} />}
        {metrics.data && (
          <Box component="dl" sx={DL}>
            {METRICS.map((m) => {
              const v = metrics.data[m.name];
              const bad = (m.name === 'handler_errors' || m.name === 'alerts_exhausted') && (v ?? 0) > 0;
              return <Fact key={m.name} label={m.label}>{v === null ? 'Not available' : bad ? <b>{v}</b> : v}</Fact>;
            })}
          </Box>
        )}
      </Panel>

      <Panel id="hl-emails" title="Email outbox (last 7 days)">
        {emails.isPending && <Loading what="email counts" />}
        {emails.isError && <ErrorNote error={emails.error} onRetry={() => emails.refetch()} />}
        {emails.data && (
          <Stack spacing={2}>
            {failed > 0 && (
              <Alert severity="error" role="status">
                {failed} email{failed === 1 ? '' : 's'} failed to send. <Link component={RouterLink} to="/admin/emails?status=FAILED" sx={{ display: 'inline-block', minHeight: 44, lineHeight: '44px' }}>Show the failed emails</Link>
              </Alert>
            )}
            <Box component="dl" sx={{ ...DL, alignItems: 'center' }}>
              {EMAIL_STATUSES.map((s) => (
                <Fact key={s} label={s}>
                  <Box sx={{ display: 'flex', gap: 1.5, alignItems: 'center' }}>
                    <EmailStatusChip status={s} />
                    <span>{s === 'FAILED' && (emails.data[s] ?? 0) > 0 ? <b>{emails.data[s]}</b> : emails.data[s] ?? 0}</span>
                  </Box>
                </Fact>
              ))}
            </Box>
            {failed === 0 && <Link component={RouterLink} to="/admin/emails" sx={{ display: 'inline-block', minHeight: 44, lineHeight: '44px' }}>Open the email log</Link>}
          </Stack>
        )}
      </Panel>
    </Stack>
  );
}
