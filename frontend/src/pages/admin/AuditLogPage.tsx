import { Fragment, useEffect, useState } from 'react';
import { Link as RouterLink, useSearchParams } from 'react-router-dom';
import { useQuery } from '@tanstack/react-query';
import {
  Alert, Box, Button, Checkbox, Chip, CircularProgress, Collapse, IconButton, Link, ListItemText, MenuItem, Paper, Stack, Table, TableBody, TableCell,
  TableContainer, TableHead, TableRow, TextField, Typography,
} from '@mui/material';
import DownloadIcon from '@mui/icons-material/Download';
import ExpandMoreIcon from '@mui/icons-material/ExpandMore';
import { api } from '../../api';
import ErrorNote from '../../components/ErrorNote';
import PagingBar from '../../components/PagingBar';
import { useDebounced } from '../../components/useDebounced';
import type { AdminUser } from './UsersPage';

/** Mirror of the backend AuditAction enum. */
export const AUDIT_ACTIONS = [
  'LOGIN_SUCCESS', 'LOGIN_FAILED', 'ACCOUNT_LOCKED', 'LOGOUT', 'PASSWORD_CHANGED', 'PASSWORD_RESET_REQUESTED', 'PASSWORD_RESET_DONE',
  'USER_CREATED', 'USER_UPDATED', 'USER_ROLE_CHANGED', 'USER_DEACTIVATED', 'USER_ACTIVATED', 'USER_UNLOCKED', 'INVITE_SENT',
  'SETTING_CHANGED', 'ROOM_CREATED', 'ROOM_UPDATED', 'ROOM_DEACTIVATED', 'ROOM_ACTIVATED',
  'CHECKED_IN', 'ROOM_CONFLICT_CONFIRMED', 'STARTED', 'OVERTIME_STARTED', 'EXTENDED', 'TERMINATED', 'EXITED', 'EXIT_BACKDATED',
  'AUTO_CLOSED', 'ADMIN_FORCED_EXIT', 'LEFT_FLAG_SET',
  'ALERT_OPENED', 'REMINDER_SENT', 'ESCALATED', 'ALERT_EXHAUSTED', 'ACKNOWLEDGED',
  'EMAIL_QUEUED', 'EMAIL_SENT', 'EMAIL_FAILED', 'EMAIL_RESENT',
  'ID_NUMBER_VIEWED', 'EXPORT_CREATED', 'DATA_PURGED', 'CANDIDATE_ERASED',
  'TIMER_RECONCILED', 'RETENTION_RUN',
];

interface AuditRow {
  id: number; occurredAt: string | null; actorType: string | null; actor: string | null; actorRole: string | null; action: string;
  entityType: string | null; entityId: string | null; interviewId: string | null; interviewRef: string | null; details: string | null; ip: string | null;
}
interface AuditPage { items: AuditRow[]; total: number; page: number; size: number }

const PAGE_SIZE = 50;
const MIN_TARGET = { minHeight: 44, minWidth: 44 };
const FILTER_KEYS = ['from', 'to', 'actorId', 'action', 'ref'] as const;

const fmtTime = (s: string | null) => (s ? new Date(s).toLocaleString(undefined, { year: 'numeric', month: 'short', day: '2-digit', hour: '2-digit', minute: '2-digit', second: '2-digit' }) : '');

function prettyDetails(d: string | null): string {
  if (!d) return '';
  try { return JSON.stringify(JSON.parse(d), null, 2); } catch { return d; }
}

/** The filter part of the query string (shared by the search and the CSV export so they always match). */
export function filterQuery(params: URLSearchParams): URLSearchParams {
  const out = new URLSearchParams();
  for (const k of FILTER_KEYS) { const v = params.get(k); if (v) out.set(k, v); }
  return out;
}

function DetailRow({ row }: { row: AuditRow }) {
  const [open, setOpen] = useState(false);
  const hasDetails = !!row.details && row.details !== 'null';
  return (
    <Fragment>
      <TableRow hover>
        <TableCell padding="checkbox">
          {hasDetails && (
            <IconButton size="small" aria-expanded={open} aria-label={`${open ? 'Hide' : 'Show'} details for ${row.action} #${row.id}`} onClick={() => setOpen(!open)} sx={MIN_TARGET}>
              <ExpandMoreIcon sx={{ transform: open ? 'rotate(180deg)' : 'none', transition: 'transform .2s' }} />
            </IconButton>
          )}
        </TableCell>
        <TableCell sx={{ whiteSpace: 'nowrap' }}>{fmtTime(row.occurredAt)}</TableCell>
        <TableCell>
          {row.actor ?? row.actorType}
          {row.actorRole && <Chip size="small" variant="outlined" label={row.actorRole} sx={{ ml: 1 }} />}
        </TableCell>
        <TableCell><Typography variant="body2" sx={{ fontFamily: 'monospace' }}>{row.action}</Typography></TableCell>
        <TableCell sx={{ wordBreak: 'break-all' }}>{row.entityType}{row.entityId ? ` ${row.entityId}` : ''}</TableCell>
        <TableCell>
          {row.interviewRef && <Link component={RouterLink} to={`/admin/audit?ref=${encodeURIComponent(row.interviewRef)}`}>{row.interviewRef}</Link>}
        </TableCell>
        <TableCell>{row.ip}</TableCell>
      </TableRow>
      {hasDetails && (
        <TableRow>
          <TableCell colSpan={7} sx={{ py: 0, borderBottom: open ? undefined : 'none' }}>
            <Collapse in={open} unmountOnExit>
              <Box component="pre" aria-label={`Details of ${row.action} #${row.id}`} tabIndex={0} sx={{ m: 1, p: 1.5, bgcolor: 'action.hover', borderRadius: 1, fontSize: 13, overflow: 'auto', whiteSpace: 'pre-wrap', wordBreak: 'break-word' }}>{prettyDetails(row.details)}</Box>
            </Collapse>
          </TableCell>
        </TableRow>
      )}
    </Fragment>
  );
}

export default function AuditLogPage() {
  const [params, setParams] = useSearchParams();
  const from = params.get('from') ?? '';
  const to = params.get('to') ?? '';
  const actorId = params.get('actorId') ?? '';
  const actions = (params.get('action') ?? '').split(',').filter(Boolean);
  const ref = params.get('ref') ?? '';
  const page = Math.max(0, Number(params.get('page') ?? '0') || 0);

  const setParam = (changes: Record<string, string>) => {
    const n = new URLSearchParams(params);
    for (const [k, v] of Object.entries(changes)) { if (v) n.set(k, v); else n.delete(k); }
    if (!('page' in changes)) n.delete('page'); // any filter change goes back to page 1
    setParams(n, { replace: true });
  };

  // free-text ref: keep a local copy so typing is smooth, push to the URL when the user pauses
  const [refText, setRefText] = useState(ref);
  const debouncedRef = useDebounced(refText.trim());
  useEffect(() => { if (debouncedRef !== ref) setParam({ ref: debouncedRef }); /* eslint-disable-next-line react-hooks/exhaustive-deps */ }, [debouncedRef]);
  useEffect(() => { setRefText(ref); }, [ref]); // when the URL changes from outside (a ref link)

  const users = useQuery({ queryKey: ['admin-users', '', '', ''], queryFn: () => api<AdminUser[]>('GET', '/api/admin/users') });

  const filters = filterQuery(params);
  const rangeError = from && to && from > to ? 'The "from" date must not be after the "to" date.' : '';
  const search = new URLSearchParams(filters);
  search.set('page', String(page));
  search.set('size', String(PAGE_SIZE));
  const list = useQuery({ queryKey: ['admin-audit', filters.toString(), page], queryFn: () => api<AuditPage>('GET', `/api/admin/audit?${search}`), enabled: !rangeError, placeholderData: (p) => p });
  const exportHref = `/api/admin/audit/export${filters.toString() ? `?${filters}` : ''}`;

  return (
    <Stack spacing={2}>
      <Box sx={{ display: 'flex', alignItems: 'center', gap: 2, flexWrap: 'wrap' }}>
        <Typography variant="h5" component="h1" sx={{ flexGrow: 1 }}>Audit log</Typography>
        <Button component="a" href={exportHref} download variant="outlined" startIcon={<DownloadIcon />} sx={MIN_TARGET}>Export CSV</Button>
      </Box>

      <Paper variant="outlined" sx={{ p: 2 }} component="form" role="search" aria-label="Filter audit log" onSubmit={(e: React.FormEvent) => e.preventDefault()}>
        <Stack spacing={2}>
          <Stack direction={{ xs: 'column', md: 'row' }} spacing={2}>
            <TextField label="From date" type="date" value={from} onChange={(e) => setParam({ from: e.target.value })} InputLabelProps={{ shrink: true }} />
            <TextField label="To date" type="date" value={to} onChange={(e) => setParam({ to: e.target.value })} InputLabelProps={{ shrink: true }}
              error={!!rangeError} helperText={rangeError} />
            <TextField label="Actor" select value={actorId} onChange={(e) => setParam({ actorId: e.target.value })} sx={{ minWidth: 220 }}
              helperText={users.isError ? 'The user list could not be loaded.' : undefined} error={users.isError}>
              <MenuItem value="">Anyone</MenuItem>
              {(users.data ?? []).map((u) => <MenuItem key={u.id} value={u.id}>{u.name} ({u.role.toLowerCase()})</MenuItem>)}
            </TextField>
            <TextField label="Interview reference" value={refText} onChange={(e) => setRefText(e.target.value)} placeholder="e.g. IV-2026-0007" />
          </Stack>
          <TextField label="Actions" select value={actions} sx={{ maxWidth: 640 }}
            SelectProps={{ multiple: true, renderValue: (v) => ((v as string[]).length ? (v as string[]).join(', ') : 'All actions'), displayEmpty: true }}
            InputLabelProps={{ shrink: true }}
            onChange={(e) => { const v = e.target.value as unknown as string[] | string; setParam({ action: (Array.isArray(v) ? v : v.split(',')).join(',') }); }}>
            {AUDIT_ACTIONS.map((a) => (
              <MenuItem key={a} value={a}>
                <Checkbox checked={actions.includes(a)} tabIndex={-1} disableRipple />
                <ListItemText primary={a} />
              </MenuItem>
            ))}
          </TextField>
          {actions.length > 0 && <Box><Button size="small" onClick={() => setParam({ action: '' })} sx={MIN_TARGET}>Clear action filter</Button></Box>}
        </Stack>
      </Paper>

      {list.isError && <ErrorNote error={list.error} onRetry={() => list.refetch()} />}
      {list.isPending && !rangeError && <Box sx={{ display: 'flex', justifyContent: 'center', p: 4 }}><CircularProgress aria-label="Loading audit log" /></Box>}
      {list.data && list.data.items.length === 0 && <Alert severity="info">No audit entries match these filters.</Alert>}
      {list.data && list.data.items.length > 0 && (
        <>
          <TableContainer component={Paper} variant="outlined" sx={{ overflowX: 'auto' }}>
            <Table aria-label="Audit entries" size="small">
              <TableHead>
                <TableRow>
                  <TableCell padding="checkbox"><span style={{ position: 'absolute', left: -9999 }}>Details</span></TableCell>
                  <TableCell>Time</TableCell><TableCell>Actor</TableCell><TableCell>Action</TableCell><TableCell>Entity</TableCell><TableCell>Interview</TableCell><TableCell>IP</TableCell>
                </TableRow>
              </TableHead>
              <TableBody>{list.data.items.map((r) => <DetailRow key={r.id} row={r} />)}</TableBody>
            </Table>
          </TableContainer>
          <PagingBar page={page} size={list.data.size} total={list.data.total} onPage={(p) => setParam({ page: p ? String(p) : '' })} />
        </>
      )}
    </Stack>
  );
}
