import { useEffect, useRef, useState, type ReactNode, type SyntheticEvent } from 'react';
import { Link as RouterLink, useSearchParams } from 'react-router-dom';
import { useQuery } from '@tanstack/react-query';
import {
  Alert, Box, Button, Checkbox, CircularProgress, FormControlLabel, IconButton, Link, ListItemText, MenuItem, Paper, Stack, Tab, Table, TableBody, TableCell,
  TableContainer, TableHead, TableRow, Tabs, TextField, Tooltip, Typography, useTheme,
} from '@mui/material';
import DownloadIcon from '@mui/icons-material/Download';
import InfoOutlinedIcon from '@mui/icons-material/InfoOutlined';
import { api, ApiError } from '../../../api';
import ErrorNote from '../../../components/ErrorNote';
import { errorText } from '../../../components/errorText';
import { STATUS_LABEL } from '../../../components/StatusChip';
import type { InterviewStatus } from '../../../types';
import { usePublicSettings } from '../../guard/guardData';
import { ALL_STATUSES } from '../dashboard/adminFilters';
import type { AdminUser } from '../UsersPage';
import { BarChart, ColumnChart, LineChart } from './charts';
import { EXPORT_MAX_ROWS, FILTER_KEYS, dash, effectiveFilters, fmtCount, fmtMinutes, fmtPct, fmtSeconds, rangeProblem, reportQuery, withParams } from './reportFilters';
import { downloadExport, type ExportFormat } from './reportApi';
import type { Breakdown, ResponseTimes, Stats, Summary, TimeSeries } from './reportTypes';

const MIN_TARGET = { minHeight: 44, minWidth: 44 };
type By = 'interviewer' | 'room' | 'position';
const BY_TABS: { value: By; label: string }[] = [{ value: 'interviewer', label: 'By interviewer' }, { value: 'room', label: 'By room' }, { value: 'position', label: 'By position' }];

/** Every metric has one definition (spec section 4); it is shown on hover and on keyboard focus. */
export const DEFINITIONS = {
  interviews: 'Interviews with a check-in time inside the date range (company time zone).',
  duration: 'Average of exit time minus check-in time over interviews that ended normally. Auto-closed, admin-forced and back-dated exits are left out (and counted separately) so they do not distort the average. Interviews still inside are not included.',
  overtime: 'Interviews that went past the first deadline at least once, and their share of all interviews in the range.',
  terminated: 'Interviews that reached the final deadline and were ended by the system, and their share of all interviews in the range.',
  ack: 'Average of acknowledgement time minus alert-opened time over alerts that were acknowledged.',
  needsReview: 'Auto-closed, admin-forced and back-dated exits: the interviews whose recorded times may not be real.',
  peak: 'Check-ins per hour of the day, in the company time zone.',
  extensions: 'How many interviews used 0, 1, 2 ... extensions.',
} as const;

function Definition({ text, subject }: { text: string; subject: string }) {
  return (
    <Tooltip title={text} arrow enterTouchDelay={0}>
      <IconButton size="small" aria-label={`Definition of ${subject}`} sx={{ ml: 0.5, p: 0.25 }}><InfoOutlinedIcon fontSize="inherit" /></IconButton>
    </Tooltip>
  );
}

function Tile({ label, value, sub, definition, attention }: { label: string; value: string; sub?: ReactNode; definition: string; attention?: boolean }) {
  return (
    <Paper variant="outlined" component="li" sx={{ p: 2, listStyle: 'none', borderWidth: attention ? 3 : 1, borderColor: attention ? 'warning.main' : 'divider' }}>
      <Typography variant="body2" color="text.secondary" component="p" sx={{ display: 'flex', alignItems: 'center' }}>{label}<Definition text={definition} subject={label.toLowerCase()} /></Typography>
      <Typography variant="h4" component="p" sx={{ fontWeight: 700, fontVariantNumeric: 'tabular-nums' }} aria-label={`${label}: ${value === dash ? 'no data' : value}`}>{value}</Typography>
      {sub && <Typography variant="body2" color="text.secondary" component="div">{sub}</Typography>}
    </Paper>
  );
}

function Section({ title, definition, children }: { title: string; definition?: string; children: ReactNode }) {
  return (
    <Paper variant="outlined" component="section" aria-label={title} sx={{ p: 2 }}>
      <Typography variant="h6" component="h2" sx={{ mb: 1.5, display: 'flex', alignItems: 'center' }}>{title}{definition && <Definition text={definition} subject={title.toLowerCase()} />}</Typography>
      {children}
    </Paper>
  );
}

function Loading({ what }: { what: string }) { return <Box role="status" sx={{ p: 2 }}><CircularProgress size={24} aria-label={`Loading ${what}`} /></Box>; }

// ---- filters ------------------------------------------------------------------------------------------------------

function FilterBar({ filters, params, problem, onChange, onClear }: { filters: Record<string, string>; params: URLSearchParams; problem: string; onChange: (c: Record<string, string>) => void; onClear: () => void }) {
  const interviewers = useQuery({ queryKey: ['admin-users', 'INTERVIEWER'], queryFn: () => api<AdminUser[]>('GET', '/api/admin/users?role=INTERVIEWER') });
  const rooms = useQuery({ queryKey: ['admin-rooms'], queryFn: () => api<{ id: string; name: string; active: boolean }[]>('GET', '/api/admin/rooms') });
  const statuses = (filters.status ?? '').split(',').filter(Boolean);
  const position = params.get('position') ?? '';
  // Typing is pushed to the URL 300 ms after the last keystroke. The timer is started by the keystroke itself (not by an effect on a
  // debounced copy), so "reset, then type the same text again" works; the latest onChange is kept in a ref so a filter picked in
  // the meantime is not overwritten.
  const [text, setText] = useState(position);
  const timer = useRef<ReturnType<typeof setTimeout>>();
  const latest = useRef(onChange);
  latest.current = onChange;
  const typed = (v: string) => { setText(v); clearTimeout(timer.current); timer.current = setTimeout(() => latest.current({ position: v.trim() }), 300); };
  useEffect(() => () => clearTimeout(timer.current), []);
  useEffect(() => { clearTimeout(timer.current); setText(position); }, [position]); // the URL changed (reset, a link): the box follows it
  const anyFilter = FILTER_KEYS.some((k) => params.get(k));
  return (
    <Paper variant="outlined" sx={{ p: 2 }} component="form" role="search" aria-label="Report filters" onSubmit={(e: React.FormEvent) => e.preventDefault()}>
      <Stack spacing={2}>
        <Stack direction={{ xs: 'column', md: 'row' }} spacing={2} useFlexGap flexWrap="wrap">
          <TextField label="From date" type="date" value={filters.from} onChange={(e) => onChange({ from: e.target.value })} InputLabelProps={{ shrink: true }} error={!!problem} />
          <TextField label="To date" type="date" value={filters.to} onChange={(e) => onChange({ to: e.target.value })} InputLabelProps={{ shrink: true }} error={!!problem} helperText={problem} />
          <TextField label="Interviewer" select value={filters.interviewerId ?? ''} onChange={(e) => onChange({ interviewerId: e.target.value })} sx={{ minWidth: 200 }}
            error={interviewers.isError} helperText={interviewers.isError ? 'The interviewer list could not be loaded.' : undefined}>
            <MenuItem value="">Anyone</MenuItem>
            {(interviewers.data ?? []).map((u) => <MenuItem key={u.id} value={u.id}>{u.name}{u.active ? '' : ' (inactive)'}</MenuItem>)}
          </TextField>
          <TextField label="Room" select value={filters.roomId ?? ''} onChange={(e) => onChange({ roomId: e.target.value })} sx={{ minWidth: 160 }}
            error={rooms.isError} helperText={rooms.isError ? 'The room list could not be loaded.' : undefined}>
            <MenuItem value="">Any room</MenuItem>
            {(rooms.data ?? []).map((r) => <MenuItem key={r.id} value={r.id}>{r.name}{r.active ? '' : ' (inactive)'}</MenuItem>)}
          </TextField>
          <TextField label="Status" select value={statuses} sx={{ minWidth: 220 }} InputLabelProps={{ shrink: true }}
            SelectProps={{ multiple: true, displayEmpty: true, renderValue: (v) => ((v as string[]).length ? (v as string[]).map((s) => STATUS_LABEL[s as InterviewStatus] ?? s).join(', ') : 'Any status') }}
            onChange={(e) => { const v = e.target.value as unknown as string[] | string; onChange({ status: (Array.isArray(v) ? v : v.split(',')).join(',') }); }}>
            {ALL_STATUSES.map((s) => <MenuItem key={s} value={s}><Checkbox checked={statuses.includes(s)} tabIndex={-1} disableRipple /><ListItemText primary={STATUS_LABEL[s]} /></MenuItem>)}
          </TextField>
          <TextField label="Position contains" value={text} onChange={(e) => typed(e.target.value)} sx={{ minWidth: 200 }} />
        </Stack>
        {anyFilter && <Box><Button size="small" onClick={onClear} sx={MIN_TARGET}>Reset to the last 30 days</Button></Box>}
      </Stack>
    </Paper>
  );
}

// ---- tables -------------------------------------------------------------------------------------------------------

function BreakdownTable({ data, firstColumn }: { data: Breakdown; firstColumn: string }) {
  if (data.rows.length === 0) return <Alert severity="info">No interviews in this range.</Alert>;
  const n = (s: Stats, k: 'overtime' | 'terminated') => `${s[k]}${s[k === 'overtime' ? 'overtimePct' : 'terminatedPct'] === undefined ? '' : ` (${fmtPct(s[k === 'overtime' ? 'overtimePct' : 'terminatedPct'])})`}`;
  return (
    // a sideways-scrolling area must be reachable by keyboard (axe: scrollable-region-focusable)
    <TableContainer tabIndex={0} role="region" aria-label={`Scrollable table: interviews ${firstColumn.toLowerCase()}`} sx={{ overflowX: 'auto' }}>
      <Table size="small" aria-label={`Interviews ${firstColumn.toLowerCase()}`}>
        <TableHead>
          <TableRow>
            <TableCell>{firstColumn}</TableCell><TableCell align="right">Interviews</TableCell><TableCell align="right">Average duration</TableCell>
            <TableCell align="right">Overtime</TableCell><TableCell align="right">Terminated</TableCell><TableCell align="right">Average acknowledgement</TableCell><TableCell align="right">Unanswered alerts</TableCell>
          </TableRow>
        </TableHead>
        <TableBody>
          {data.rows.map((r) => (
            <TableRow key={r.id ?? r.label} hover>
              <TableCell component="th" scope="row">{r.label}</TableCell>
              <TableCell align="right">{fmtCount(r.stats.interviews)}</TableCell>
              <TableCell align="right">{fmtMinutes(r.stats.avgDurationSeconds)}</TableCell>
              <TableCell align="right">{n(r.stats, 'overtime')}</TableCell>
              <TableCell align="right">{n(r.stats, 'terminated')}</TableCell>
              <TableCell align="right">{fmtSeconds(r.stats.avgAckSeconds)}</TableCell>
              <TableCell align="right">{fmtCount(r.stats.unanswered)}</TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
    </TableContainer>
  );
}

function DayTable({ data }: { data: TimeSeries }) {
  return (
    <TableContainer tabIndex={0} role="region" aria-label="Scrollable table: interviews per day" sx={{ maxHeight: 320, overflow: 'auto' }}>
      <Table size="small" stickyHeader aria-label="Interviews per day">
        <TableHead><TableRow><TableCell>Date</TableCell><TableCell align="right">Interviews</TableCell><TableCell align="right">Overtime</TableCell><TableCell align="right">Terminated</TableCell><TableCell align="right">Average duration</TableCell></TableRow></TableHead>
        <TableBody>
          {data.points.map((p) => (
            <TableRow key={p.date}><TableCell component="th" scope="row">{p.date}</TableCell><TableCell align="right">{p.stats.interviews}</TableCell><TableCell align="right">{p.stats.overtime}</TableCell>
              <TableCell align="right">{p.stats.terminated}</TableCell><TableCell align="right">{fmtMinutes(p.stats.avgDurationSeconds)}</TableCell></TableRow>
          ))}
        </TableBody>
      </Table>
    </TableContainer>
  );
}

// ---- export -------------------------------------------------------------------------------------------------------

function ExportPanel({ query, disabled, total }: { query: URLSearchParams; disabled: boolean; total: number | undefined }) {
  const [contact, setContact] = useState(false);
  const [busy, setBusy] = useState<ExportFormat | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [done, setDone] = useState('');
  const tooMany = total !== undefined && total > EXPORT_MAX_ROWS;
  const run = async (format: ExportFormat) => {
    setBusy(format); setError(null); setDone('');
    try {
      const rows = await downloadExport(format, query, contact);
      setDone(`Your ${format === 'csv' ? 'CSV' : 'Excel'} file was downloaded${rows === null ? '' : ` (${fmtCount(rows)} rows)`}.`);
    } catch (e) { setError(e); } finally { setBusy(null); }
  };
  return (
    <Section title="Export">
      <Stack spacing={1.5}>
        <Typography variant="body2" color="text.secondary">The interview list of the filters above: reference, candidate, position, interviewer, room, times, duration, extensions, overtime, termination, acknowledgement time and exit type. Photo and ID number are never exported.</Typography>
        <FormControlLabel control={<Checkbox checked={contact} onChange={(e) => setContact(e.target.checked)} />} label="Include candidate phone and email (this is recorded in the audit log)" />
        {tooMany && <Alert severity="warning">This range has {fmtCount(total)} interviews; an export is limited to {fmtCount(EXPORT_MAX_ROWS)} rows. Narrow the date range or add a filter.</Alert>}
        <Stack direction="row" spacing={2} useFlexGap flexWrap="wrap">
          <Button variant="contained" startIcon={busy === 'csv' ? <CircularProgress size={18} color="inherit" /> : <DownloadIcon />} disabled={disabled || tooMany || busy !== null} onClick={() => void run('csv')} sx={MIN_TARGET}>Download CSV</Button>
          <Button variant="outlined" startIcon={busy === 'xlsx' ? <CircularProgress size={18} /> : <DownloadIcon />} disabled={disabled || tooMany || busy !== null} onClick={() => void run('xlsx')} sx={MIN_TARGET}>Download Excel</Button>
        </Stack>
        {error != null && <Alert severity="error" role="alert">{error instanceof ApiError && error.code === 'EXPORT_TOO_LARGE' ? error.message : errorText(error)}</Alert>}
        {done && <Alert severity="success" role="status">{done}</Alert>}
      </Stack>
    </Section>
  );
}

// ---- the page -----------------------------------------------------------------------------------------------------

export default function ReportsPage() {
  const theme = useTheme();
  const [params, setParams] = useSearchParams();
  const settings = usePublicSettings();
  const timeZone = settings.data?.companyTimezone;
  const ready = settings.isSuccess || settings.isError; // wait for the company zone so "last 30 days" is computed in it
  const filters = effectiveFilters(params, timeZone);
  const problem = rangeProblem(filters.from, filters.to);
  const query = reportQuery(filters);
  const q = query.toString();
  const enabled = ready && !problem;
  const by: By = (BY_TABS.map((t) => t.value) as string[]).includes(params.get('by') ?? '') ? (params.get('by') as By) : 'interviewer';

  const change = (changes: Record<string, string>) => setParams(withParams(params, changes), { replace: true });

  const summary = useQuery({ queryKey: ['admin', 'reports', 'summary', q], queryFn: () => api<Summary>('GET', `/api/admin/reports/summary?${q}`), enabled, placeholderData: (p) => p });
  const byDay = useQuery({ queryKey: ['admin', 'reports', 'by-day', q], queryFn: () => api<TimeSeries>('GET', `/api/admin/reports/by-day?${q}`), enabled, placeholderData: (p) => p });
  const breakdown = useQuery({ queryKey: ['admin', 'reports', `by-${by}`, q], queryFn: () => api<Breakdown>('GET', `/api/admin/reports/by-${by}?${q}`), enabled, placeholderData: (p) => p });
  const response = useQuery({ queryKey: ['admin', 'reports', 'response-times', q], queryFn: () => api<ResponseTimes>('GET', `/api/admin/reports/response-times?${q}`), enabled, placeholderData: (p) => p });

  // while the range is invalid nothing is shown (the query keeps its previous result as placeholder data, which must not leak through)
  const sum = problem ? undefined : summary.data;
  const days = problem ? undefined : byDay.data;
  const split = problem ? undefined : breakdown.data;
  const resp = problem ? undefined : response.data;
  const s = sum?.stats;
  const filterNames = FILTER_KEYS.filter((k) => k !== 'from' && k !== 'to' && filters[k]).map((k) => k === 'interviewerId' ? 'one interviewer' : k === 'roomId' ? 'one room' : k === 'status' ? `status ${filters.status}` : `position contains "${filters.position}"`);
  const hours = Array.from({ length: 24 }, (_, h) => `${String(h).padStart(2, '0')}:00`);

  return (
    <Stack spacing={3}>
      <Typography variant="h5" component="h1">Reports</Typography>
      <FilterBar filters={filters} params={params} problem={problem} onChange={change} onClear={() => setParams(new URLSearchParams(), { replace: true })} />

      <Typography variant="body2" color="text.secondary" role="status" data-testid="report-scope">
        {problem ? 'Fix the date range to see the report.' : `${filters.from} to ${filters.to}${sum ? ` (${sum.range.days} day${sum.range.days === 1 ? '' : 's'})` : ''} · time zone ${sum?.range.timeZone ?? timeZone ?? '…'} · ${filterNames.length ? filterNames.join(', ') : 'no other filters'}`}
      </Typography>

      {summary.isError && <ErrorNote error={summary.error} onRetry={() => void summary.refetch()} />}
      {enabled && summary.isPending && <Loading what="report" />}

      {s && (
        <Box component="ul" aria-label="Summary" sx={{ m: 0, p: 0, display: 'grid', gap: 2, gridTemplateColumns: { xs: '1fr', sm: 'repeat(2, 1fr)', lg: 'repeat(4, 1fr)' } }}>
          <Tile label="Interviews" value={fmtCount(s.interviews)} definition={DEFINITIONS.interviews}
            sub={`${fmtCount(s.exited)} finished, ${fmtCount(s.open)} still inside`} />
          <Tile label="Average interview duration" value={fmtMinutes(s.avgDurationSeconds)} definition={DEFINITIONS.duration}
            sub={s.normalExits === 0 ? 'No finished interviews in this range.' : <>Median {fmtMinutes(s.medianDurationSeconds)} · 90th percentile {fmtMinutes(s.p90DurationSeconds)}<br />From {fmtCount(s.normalExits)} normal exits; {fmtCount(s.excluded)} left out (auto-closed, forced or back-dated)</>} />
          <Tile label="Overtime" value={fmtCount(s.overtime)} definition={DEFINITIONS.overtime} attention={s.overtime > 0} sub={`${fmtPct(s.overtimePct)} of interviews`} />
          <Tile label="Terminated" value={fmtCount(s.terminated)} definition={DEFINITIONS.terminated} attention={s.terminated > 0} sub={`${fmtPct(s.terminatedPct)} of interviews`} />
          <Tile label="Average acknowledgement time" value={fmtSeconds(s.avgAckSeconds)} definition={DEFINITIONS.ack}
            sub={`${fmtCount(s.alerts)} alerts · ${fmtCount(s.unanswered)} unanswered · ${fmtCount(s.escalations)} escalated`} />
          <Tile label="Needs review" value={fmtCount(s.excluded)} definition={DEFINITIONS.needsReview} attention={s.excluded > 0}
            sub={<Link component={RouterLink} to="/admin?tab=review">Open the review list</Link>} />
        </Box>
      )}

      {days && (
        <Section title="Interviews per day">
          <LineChart label={`Interviews and overtime per day, ${days.range.from} to ${days.range.to}`} dates={days.points.map((p) => p.date)}
            series={[{ name: 'Interviews', values: days.points.map((p) => p.stats.interviews), color: theme.palette.primary.main },
              { name: 'Overtime', values: days.points.map((p) => p.stats.overtime), color: theme.palette.warning.main, dashed: true }]} />
          <Box component="details" sx={{ mt: 1 }}><summary style={{ cursor: 'pointer', minHeight: 44, display: 'flex', alignItems: 'center' }}>Show as table</summary><DayTable data={days} /></Box>
        </Section>
      )}

      {sum && (
        <Box sx={{ display: 'grid', gap: 2, gridTemplateColumns: { xs: '1fr', md: '2fr 1fr' } }}>
          <Section title="Check-ins by hour of day" definition={DEFINITIONS.peak}><ColumnChart label="Check-ins by hour of day" values={sum.peakHours} labels={hours} unit="check-ins" /></Section>
          <Section title="Extensions used" definition={DEFINITIONS.extensions}>
            <BarChart label="Interviews by number of extensions used" empty="No interviews in this range."
              items={sum.extensionUsage.map((e) => ({ label: e.extensions === 1 ? '1 extension' : `${e.extensions} extensions`, value: e.interviews }))} />
          </Section>
        </Box>
      )}

      <Section title="Breakdown">
        <Tabs value={by} aria-label="Break the numbers down by" onChange={(_: SyntheticEvent, v: By) => change({ by: v === 'interviewer' ? '' : v })} sx={{ mb: 2 }}>
          {BY_TABS.map((t) => <Tab key={t.value} value={t.value} label={t.label} id={`tab-${t.value}`} aria-controls="panel-breakdown" sx={{ minHeight: 48 }} />)}
        </Tabs>
        <Stack spacing={2} role="tabpanel" id="panel-breakdown" aria-labelledby={`tab-${by}`}>
          {breakdown.isError && <ErrorNote error={breakdown.error} onRetry={() => void breakdown.refetch()} />}
          {enabled && breakdown.isPending && <Loading what="breakdown" />}
          {split && split.dimension === by && (
            <>
              <BarChart label={`Interviews ${BY_TABS.find((t) => t.value === by)?.label.toLowerCase()}`} items={split.rows.slice(0, 15).map((r) => ({ label: r.label, value: r.stats.interviews }))} empty="No interviews in this range." />
              <BreakdownTable data={split} firstColumn={by === 'interviewer' ? 'Interviewer' : by === 'room' ? 'Room' : 'Position'} />
            </>
          )}
        </Stack>
      </Section>

      {resp && (
        <Section title="Alert response times" definition={DEFINITIONS.ack}>
          {resp.alerts === 0 ? <Typography color="text.secondary">No overtime alerts in this range.</Typography> : (
            <Box component="dl" sx={{ m: 0, display: 'grid', gridTemplateColumns: { xs: '1fr 1fr', md: 'repeat(4, 1fr)' }, gap: 2 }}>
              {[['Average', fmtSeconds(resp.avgSeconds)], ['Median', fmtSeconds(resp.medianSeconds)], ['90th percentile', fmtSeconds(resp.p90Seconds)],
                ['Alerts', fmtCount(resp.alerts)], ['Acknowledged', fmtCount(resp.acknowledged)], ['Unanswered', fmtCount(resp.unanswered)],
                ['Escalated', fmtCount(resp.escalations)], ['Acknowledged by email link / dashboard / admin', `${resp.byEmailLink} / ${resp.byDashboard} / ${resp.byAdminOnBehalf}`]].map(([k, v]) => (
                <Box key={k}><Typography component="dt" variant="body2" color="text.secondary">{k}</Typography><Typography component="dd" variant="h6" sx={{ m: 0, fontVariantNumeric: 'tabular-nums' }}>{v}</Typography></Box>
              ))}
            </Box>
          )}
        </Section>
      )}

      <ExportPanel query={query} disabled={!enabled} total={s?.interviews} />
    </Stack>
  );
}
