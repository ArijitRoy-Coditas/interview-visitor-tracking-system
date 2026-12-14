import { useState } from 'react';
import { Link as RouterLink, useSearchParams } from 'react-router-dom';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  alpha, Alert, Box, Button, Chip, CircularProgress, Divider, Drawer, IconButton, Link, MenuItem, Paper, Stack, Table, TableBody, TableCell, TableContainer,
  TableHead, TableRow, TextField, Typography,
} from '@mui/material';
import CloseIcon from '@mui/icons-material/Close';
import CheckCircleIcon from '@mui/icons-material/CheckCircle';
import ErrorIcon from '@mui/icons-material/Error';
import ReplayIcon from '@mui/icons-material/Replay';
import { api } from '../../api';
import ConfirmDialog from '../../components/ConfirmDialog';
import ErrorNote from '../../components/ErrorNote';
import PagingBar from '../../components/PagingBar';
import { useDebounced } from '../../components/useDebounced';
import EmailStatusChip, { EMAIL_STATUSES, EMAIL_STATUS_LABEL } from './EmailStatusChip';

interface EmailRow {
  id: string; type: string; status: string; to: string | null; subject: string; attempts: number; createdAt: string | null; sentAt: string | null;
  lastError: string | null; interviewId: string | null; interviewRef: string | null;
}
interface EmailPage { items: EmailRow[]; total: number; page: number; size: number }
interface Attempt { at: string | null; outcome: string; code: string; text: string; ms: number }
interface EmailDetail extends EmailRow { cc: string | null; bodyText: string | null; providerMessageId: string | null; attemptLog: Attempt[] }

export const EMAIL_TYPES = [
  'OVERTIME_ALERT', 'OVERTIME_REMINDER', 'ESCALATION', 'ALERT_EXHAUSTED', 'TERMINATED_NOTICE', 'TERMINATED_ADMIN_FYI',
  'ALERT_DELIVERY_FALLBACK', 'USER_INVITE', 'PASSWORD_RESET',
];
const PAGE_SIZE = 25;
const MIN_TARGET = { minHeight: 44, minWidth: 44 };
const when = (s: string | null) => (s ? new Date(s).toLocaleString() : '');

function AttemptOutcome({ outcome }: { outcome: string }) {
  return outcome === 'OK'
    ? <Chip size="small" color="success" variant="outlined" icon={<CheckCircleIcon />} label="OK" />
    : <Chip size="small" color="error" variant={outcome === 'PERM_FAIL' ? 'filled' : 'outlined'} icon={<ErrorIcon />} label={outcome === 'PERM_FAIL' ? 'Permanent failure' : 'Temporary failure'} />;
}

function EmailDetailDrawer({ id, onClose, onNotice }: { id: string; onClose: () => void; onNotice: (m: string) => void }) {
  const qc = useQueryClient();
  const [confirm, setConfirm] = useState(false);
  const detail = useQuery({ queryKey: ['admin-email', id], queryFn: () => api<EmailDetail>('GET', `/api/admin/emails/${id}`) });
  const resend = useMutation({
    mutationFn: () => api<{ id: string }>('POST', `/api/admin/emails/${id}/resend`),
    onSuccess: () => {
      qc.invalidateQueries({ queryKey: ['admin-emails'] });
      qc.invalidateQueries({ queryKey: ['admin-email-stats'] });
      qc.invalidateQueries({ queryKey: ['admin-email', id] });
      setConfirm(false);
      onNotice('A copy of the email was queued for sending.');
    },
  });
  const d = detail.data;
  const purged = !!d && d.subject === '(purged)' && !d.bodyText; // Module 11 blanked it: nothing left to send

  return (
    <Drawer anchor="right" open onClose={onClose} PaperProps={{ role: 'dialog', 'aria-label': 'Email details', sx: { width: { xs: '100%', sm: 560 }, p: 2 } }}>
      <Stack spacing={2}>
        <Box sx={{ display: 'flex', alignItems: 'center' }}>
          <Typography variant="h6" component="h2" sx={{ flexGrow: 1 }}>Email details</Typography>
          <IconButton aria-label="Close details" onClick={onClose} sx={MIN_TARGET}><CloseIcon /></IconButton>
        </Box>
        {detail.isPending && <Box sx={{ display: 'flex', justifyContent: 'center', p: 3 }}><CircularProgress aria-label="Loading email" /></Box>}
        {detail.isError && <ErrorNote error={detail.error} onRetry={() => detail.refetch()} />}
        {d && (
          <>
            <Box sx={{ display: 'flex', gap: 1, alignItems: 'center', flexWrap: 'wrap' }}>
              <EmailStatusChip status={d.status} />
              <Chip size="small" variant="outlined" label={d.type} />
              <Button variant="contained" startIcon={<ReplayIcon />} onClick={() => setConfirm(true)} disabled={purged} sx={{ ...MIN_TARGET, ml: 'auto' }}>Resend</Button>
            </Box>
            {purged && <Alert severity="info">The recipient and content of this email were removed by the privacy retention rules, so it cannot be re-sent. Status and times are kept.</Alert>}
            <Box component="dl" sx={{ m: 0, display: 'grid', gridTemplateColumns: 'max-content 1fr', columnGap: 2, rowGap: 0.5, '& dt': { fontWeight: 700 }, '& dd': { m: 0, wordBreak: 'break-word' } }}>
              <dt>To</dt><dd>{d.to}</dd>
              {d.cc && <><dt>Cc</dt><dd>{d.cc}</dd></>}
              <dt>Subject</dt><dd>{d.subject}</dd>
              <dt>Created</dt><dd>{when(d.createdAt)}</dd>
              <dt>Sent</dt><dd>{when(d.sentAt) || 'Not sent'}</dd>
              <dt>Attempts</dt><dd>{d.attempts}</dd>
              {d.interviewRef && <><dt>Interview</dt><dd><Link component={RouterLink} to={`/admin/audit?ref=${encodeURIComponent(d.interviewRef)}`}>{d.interviewRef}</Link></dd></>}
              {d.providerMessageId && <><dt>Provider id</dt><dd>{d.providerMessageId}</dd></>}
            </Box>
            {d.lastError && <Alert severity="error" role="alert"><strong>Last error:</strong> {d.lastError}</Alert>}
            <Divider />
            <Typography variant="subtitle1" component="h3">Message (plain text)</Typography>
            <Box component="pre" tabIndex={0} aria-label="Email body" sx={{ m: 0, p: 1.5, bgcolor: 'action.hover', borderRadius: 1, whiteSpace: 'pre-wrap', wordBreak: 'break-word', fontFamily: 'monospace', fontSize: 13, maxHeight: 320, overflow: 'auto' }}>{d.bodyText ?? ''}</Box>
            <Typography variant="subtitle1" component="h3">Delivery attempts</Typography>
            {d.attemptLog.length === 0 ? <Typography variant="body2" color="text.secondary">No attempts yet.</Typography> : (
              <TableContainer sx={{ overflowX: 'auto' }}>
                <Table size="small" aria-label="Delivery attempts">
                  <TableHead><TableRow><TableCell>Time</TableCell><TableCell>Outcome</TableCell><TableCell>Code</TableCell><TableCell>Response</TableCell><TableCell align="right">ms</TableCell></TableRow></TableHead>
                  <TableBody>
                    {d.attemptLog.map((a, i) => (
                      <TableRow key={i}>
                        <TableCell>{when(a.at)}</TableCell><TableCell><AttemptOutcome outcome={a.outcome} /></TableCell>
                        <TableCell>{a.code}</TableCell><TableCell sx={{ wordBreak: 'break-word' }}>{a.text}</TableCell><TableCell align="right">{a.ms}</TableCell>
                      </TableRow>
                    ))}
                  </TableBody>
                </Table>
              </TableContainer>
            )}
          </>
        )}
      </Stack>
      <ConfirmDialog open={confirm} title="Resend this email?" confirmLabel="Resend" busy={resend.isPending} error={resend.error}
        onClose={() => { setConfirm(false); resend.reset(); }} onConfirm={() => resend.mutate()}>
        A new copy will be queued and sent to {d?.to}. The original entry stays in the log.
      </ConfirmDialog>
    </Drawer>
  );
}

export default function EmailLogPage() {
  const [params, setParams] = useSearchParams();
  const interviewId = params.get('interviewId') ?? '';
  // a link such as /admin/emails?status=FAILED (the dashboard tile) pre-selects the filter; anything unknown is ignored
  const [status, setStatus] = useState(() => (['PENDING', 'SENDING', 'SENT', 'FAILED', 'SUPERSEDED'].includes(params.get('status') ?? '') ? (params.get('status') as string) : ''));
  const [type, setType] = useState('');
  const [search, setSearch] = useState('');
  const q = useDebounced(search.trim());
  const [page, setPage] = useState(0);
  const [openId, setOpenId] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  const qp = new URLSearchParams({ page: String(page), size: String(PAGE_SIZE) });
  if (status) qp.set('status', status);
  if (type) qp.set('type', type);
  if (q) qp.set('q', q);
  if (interviewId) qp.set('interviewId', interviewId);

  const list = useQuery({ queryKey: ['admin-emails', status, type, q, interviewId, page], queryFn: () => api<EmailPage>('GET', `/api/admin/emails?${qp}`), placeholderData: (p) => p });
  const stats = useQuery({ queryKey: ['admin-email-stats'], queryFn: () => api<Record<string, number>>('GET', '/api/admin/emails/stats') });

  const filter = (fn: () => void) => { fn(); setPage(0); };

  return (
    <Stack spacing={2}>
      <Typography variant="h5" component="h1">Email log</Typography>
      {notice && <Alert severity="success" role="status" onClose={() => setNotice(null)}>{notice}</Alert>}

      <Box component="section" aria-label="Last 7 days" sx={{ display: 'flex', gap: 1.5, flexWrap: 'wrap' }}>
        {stats.isError && <ErrorNote error={stats.error} />}
        {stats.data && EMAIL_STATUSES.map((s) => {
          const n = stats.data[s] ?? 0;
          const failed = s === 'FAILED' && n > 0;
          return (
            <Paper key={s} variant="outlined" sx={{ p: 1.5, minWidth: 130, borderColor: failed ? 'error.main' : undefined, bgcolor: failed ? (t) => alpha(t.palette.error.main, 0.08) : undefined, borderWidth: failed ? 2 : 1 }}>
              <Typography variant="caption" color="text.secondary" component="div">Last 7 days</Typography>
              <Box sx={{ display: 'flex', alignItems: 'center', gap: 1 }}>
                <Typography variant="h5" component="span" aria-label={`${n} ${EMAIL_STATUS_LABEL[s]}`}>{n}</Typography>
                <EmailStatusChip status={s} />
              </Box>
            </Paper>
          );
        })}
      </Box>

      <Paper variant="outlined" sx={{ p: 2 }} component="form" role="search" aria-label="Filter emails" onSubmit={(e: React.FormEvent) => e.preventDefault()}>
        <Stack direction={{ xs: 'column', md: 'row' }} spacing={2}>
          <TextField label="Search recipient or subject" type="search" value={search} onChange={(e) => filter(() => setSearch(e.target.value))} sx={{ flexGrow: 1 }} />
          <TextField label="Status" select value={status} onChange={(e) => filter(() => setStatus(e.target.value))} sx={{ minWidth: 170 }}>
            <MenuItem value="">All statuses</MenuItem>
            {EMAIL_STATUSES.map((s) => <MenuItem key={s} value={s}>{EMAIL_STATUS_LABEL[s]}</MenuItem>)}
          </TextField>
          <TextField label="Type" select value={type} onChange={(e) => filter(() => setType(e.target.value))} sx={{ minWidth: 230 }}>
            <MenuItem value="">All types</MenuItem>
            {EMAIL_TYPES.map((t) => <MenuItem key={t} value={t}>{t}</MenuItem>)}
          </TextField>
        </Stack>
        {interviewId && <Chip sx={{ mt: 1.5 }} label="Filtered to one interview" onDelete={() => { const n = new URLSearchParams(params); n.delete('interviewId'); setParams(n); setPage(0); }} />}
      </Paper>

      {list.isError && <ErrorNote error={list.error} onRetry={() => list.refetch()} />}
      {list.isPending && <Box sx={{ display: 'flex', justifyContent: 'center', p: 4 }}><CircularProgress aria-label="Loading emails" /></Box>}
      {list.data && list.data.items.length === 0 && <Alert severity="info">No emails match these filters.</Alert>}
      {list.data && list.data.items.length > 0 && (
        <>
          <TableContainer component={Paper} variant="outlined" sx={{ overflowX: 'auto' }}>
            <Table aria-label="Emails">
              <TableHead>
                <TableRow><TableCell>Created</TableCell><TableCell>Status</TableCell><TableCell>Type</TableCell><TableCell>To</TableCell><TableCell>Subject</TableCell>
                  <TableCell align="right">Attempts</TableCell><TableCell>Interview</TableCell><TableCell>Details</TableCell></TableRow>
              </TableHead>
              <TableBody>
                {list.data.items.map((e) => (
                  <TableRow key={e.id} hover onClick={() => setOpenId(e.id)} sx={{ cursor: 'pointer' }}>
                    <TableCell>{when(e.createdAt)}</TableCell>
                    <TableCell><EmailStatusChip status={e.status} /></TableCell>
                    <TableCell>{e.type}</TableCell>
                    <TableCell>{e.to}</TableCell>
                    <TableCell sx={{ maxWidth: 320 }}>
                      {e.subject}
                      {e.lastError && <Typography variant="caption" color="error" component="div">{e.lastError}</Typography>}
                    </TableCell>
                    <TableCell align="right">{e.attempts}</TableCell>
                    <TableCell onClick={(ev) => ev.stopPropagation()}>
                      {e.interviewRef ? <Link component={RouterLink} to={`/admin/audit?ref=${encodeURIComponent(e.interviewRef)}`} sx={{ display: 'inline-flex', alignItems: 'center', minHeight: 44 }}>{e.interviewRef}</Link> : ''}
                    </TableCell>
                    <TableCell><Button size="small" sx={MIN_TARGET} onClick={(ev) => { ev.stopPropagation(); setOpenId(e.id); }} aria-label={`View email to ${e.to}: ${e.subject}`}>View</Button></TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          </TableContainer>
          <PagingBar page={page} size={list.data.size} total={list.data.total} onPage={setPage} />
        </>
      )}

      {openId && <EmailDetailDrawer id={openId} onClose={() => setOpenId(null)} onNotice={setNotice} />}
    </Stack>
  );
}
