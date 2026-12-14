import { useState } from 'react';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { Alert, Box, Button, Chip, CircularProgress, Paper, Stack, Table, TableBody, TableCell, TableContainer, TableHead, TableRow, TextField, Typography } from '@mui/material';
import { api } from '../../api';
import type { InterviewCard } from '../../types';

export const HISTORY_PAGE_SIZE = 25;

const EXIT_LABEL: Record<NonNullable<InterviewCard['exitType']>, string> = {
  NORMAL: 'Normal exit', AUTO_CLOSED: 'Closed automatically', ADMIN_FORCED: 'Closed by admin',
};

export function formatDateTime(iso: string | null): string {
  if (!iso) return '—';
  return new Date(iso).toLocaleString('en-GB', { day: '2-digit', month: 'short', year: 'numeric', hour: '2-digit', minute: '2-digit', hour12: false });
}

export function formatDuration(fromIso: string, toIso: string | null): string {
  if (!toIso) return '—';
  const mins = Math.max(0, Math.round((Date.parse(toIso) - Date.parse(fromIso)) / 60000));
  return mins < 60 ? `${mins} min` : `${Math.floor(mins / 60)} h ${String(mins % 60).padStart(2, '0')} min`;
}

/** History tab: my exited interviews, newest first. The backend returns no total, so paging is previous/next. */
export default function InterviewerHistory() {
  const [from, setFrom] = useState('');
  const [to, setTo] = useState('');
  const [page, setPage] = useState(0);
  const invalidRange = !!from && !!to && from > to;

  const q = useQuery({
    queryKey: ['interviewer', 'history', { from, to, page, size: HISTORY_PAGE_SIZE }], // not 'live': history is not patched by events
    enabled: !invalidRange,
    placeholderData: keepPreviousData,
    queryFn: async () => {
      const p = new URLSearchParams({ scope: 'history', page: String(page), size: String(HISTORY_PAGE_SIZE) });
      if (from) p.set('from', from);
      if (to) p.set('to', to);
      return (await api<{ items: InterviewCard[]; page: number; size: number }>('GET', `/api/interviewer/interviews?${p}`)).items;
    },
  });
  const items = q.data ?? [];

  return (
    <Stack spacing={2}>
      <Stack direction={{ xs: 'column', sm: 'row' }} spacing={2} alignItems={{ sm: 'flex-start' }}>
        <TextField label="From" type="date" value={from} onChange={(e) => { setFrom(e.target.value); setPage(0); }}
          slotProps={{ inputLabel: { shrink: true }, htmlInput: { max: to || undefined } }} sx={{ '& input': { minHeight: 32 } }} />
        <TextField label="To" type="date" value={to} onChange={(e) => { setTo(e.target.value); setPage(0); }}
          error={invalidRange} helperText={invalidRange ? '"To" must not be before "From"' : undefined}
          slotProps={{ inputLabel: { shrink: true }, htmlInput: { min: from || undefined } }} sx={{ '& input': { minHeight: 32 } }} />
        {(from || to) && <Button sx={{ minHeight: 56 }} onClick={() => { setFrom(''); setTo(''); setPage(0); }}>Clear dates</Button>}
      </Stack>

      {q.isError && !invalidRange && (
        <Alert severity="error" action={<Button color="inherit" onClick={() => void q.refetch()}>Retry</Button>}>
          Could not load your history. {(q.error as Error).message}
        </Alert>
      )}
      {q.isLoading && !invalidRange && <Box role="status" sx={{ display: 'flex', gap: 1, alignItems: 'center' }}><CircularProgress size={24} /> Loading history…</Box>}
      {q.isSuccess && items.length === 0 && (
        <Typography>{page > 0 ? 'No more interviews.' : 'No finished interviews in this period.'}</Typography>
      )}
      {items.length > 0 && (
        <TableContainer component={Paper} variant="outlined">
          <Table size="small" aria-label="Interview history">
            <TableHead>
              <TableRow>
                {['Ref', 'Candidate', 'Room', 'Checked in', 'Exited', 'Duration', 'How it ended', 'Extensions used'].map((h) => <TableCell key={h} sx={{ fontWeight: 700 }}>{h}</TableCell>)}
              </TableRow>
            </TableHead>
            <TableBody>
              {items.map((c) => (
                <TableRow key={c.id} hover>
                  <TableCell>{c.ref}</TableCell>
                  <TableCell>{c.candidateName}</TableCell>
                  <TableCell>{c.roomName}</TableCell>
                  <TableCell>{formatDateTime(c.checkedInAt)}</TableCell>
                  <TableCell>{formatDateTime(c.exitedAt)}</TableCell>
                  <TableCell>{formatDuration(c.checkedInAt, c.exitedAt)}</TableCell>
                  <TableCell>
                    <Stack direction="row" spacing={0.5} alignItems="center" flexWrap="wrap" useFlexGap>
                      <span>{c.exitType ? EXIT_LABEL[c.exitType] : '—'}</span>
                      {c.exitTimeBackdated && <Chip size="small" variant="outlined" color="warning" label="Exit time corrected" />}
                    </Stack>
                  </TableCell>
                  <TableCell>{c.extensionsUsed} of {c.maxExtensions}</TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        </TableContainer>
      )}
      <Stack direction="row" spacing={2} alignItems="center" component="nav" aria-label="History pages">
        <Button variant="outlined" sx={{ minHeight: 48 }} disabled={page === 0 || q.isFetching} onClick={() => setPage((p) => p - 1)}>Previous page</Button>
        <Typography aria-live="polite">Page {page + 1}</Typography>
        <Button variant="outlined" sx={{ minHeight: 48 }} disabled={items.length < HISTORY_PAGE_SIZE || q.isFetching || invalidRange} onClick={() => setPage((p) => p + 1)}>Next page</Button>
      </Stack>
    </Stack>
  );
}
