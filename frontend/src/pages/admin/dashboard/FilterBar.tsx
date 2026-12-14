import { useEffect, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Box, Button, Checkbox, ListItemText, MenuItem, Paper, Stack, TextField } from '@mui/material';
import { api } from '../../../api';
import { STATUS_LABEL } from '../../../components/StatusChip';
import { useDebounced } from '../../../components/useDebounced';
import type { InterviewStatus } from '../../../types';
import type { AdminUser } from '../UsersPage';
import { ALL_STATUSES, FILTER_KEYS, rangeError, readStatuses } from './adminFilters';

interface Props {
  params: URLSearchParams;
  onChange: (changes: Record<string, string>) => void;
  onClear: () => void;
}

/** Date range, interviewer, room, status and free-text search. Everything is written to the URL by `onChange`. */
export default function FilterBar({ params, onChange, onClear }: Props) {
  const from = params.get('from') ?? '', to = params.get('to') ?? '';
  const q = params.get('q') ?? '';
  const statuses = readStatuses(params);
  const error = rangeError(params);

  const interviewers = useQuery({ queryKey: ['admin-users', 'INTERVIEWER'], queryFn: () => api<AdminUser[]>('GET', '/api/admin/users?role=INTERVIEWER') });
  const rooms = useQuery({ queryKey: ['admin-rooms'], queryFn: () => api<{ id: string; name: string; active: boolean }[]>('GET', '/api/admin/rooms') });

  // free text: type smoothly, push to the URL when the user pauses
  const [text, setText] = useState(q);
  const debounced = useDebounced(text.trim());
  useEffect(() => { if (debounced !== q) onChange({ q: debounced }); /* eslint-disable-next-line react-hooks/exhaustive-deps */ }, [debounced]);
  useEffect(() => { setText(q); }, [q]); // the URL changed from outside (a tile link, Clear filters)

  const anyFilter = FILTER_KEYS.some((k) => params.get(k));

  return (
    <Paper variant="outlined" sx={{ p: 2 }} component="form" role="search" aria-label="Filter interviews" onSubmit={(e: React.FormEvent) => e.preventDefault()}>
      <Stack spacing={2}>
        <Stack direction={{ xs: 'column', md: 'row' }} spacing={2} useFlexGap flexWrap="wrap">
          <TextField label="From date" type="date" value={from} onChange={(e) => onChange({ from: e.target.value })} InputLabelProps={{ shrink: true }} />
          <TextField label="To date" type="date" value={to} onChange={(e) => onChange({ to: e.target.value })} InputLabelProps={{ shrink: true }} error={!!error} helperText={error} />
          <TextField label="Interviewer" select value={params.get('interviewerId') ?? ''} onChange={(e) => onChange({ interviewerId: e.target.value })} sx={{ minWidth: 200 }}
            error={interviewers.isError} helperText={interviewers.isError ? 'The interviewer list could not be loaded.' : undefined}>
            <MenuItem value="">Anyone</MenuItem>
            {(interviewers.data ?? []).map((u) => <MenuItem key={u.id} value={u.id}>{u.name}{u.active ? '' : ' (inactive)'}</MenuItem>)}
          </TextField>
          <TextField label="Room" select value={params.get('roomId') ?? ''} onChange={(e) => onChange({ roomId: e.target.value })} sx={{ minWidth: 160 }}
            error={rooms.isError} helperText={rooms.isError ? 'The room list could not be loaded.' : undefined}>
            <MenuItem value="">Any room</MenuItem>
            {(rooms.data ?? []).map((r) => <MenuItem key={r.id} value={r.id}>{r.name}{r.active ? '' : ' (inactive)'}</MenuItem>)}
          </TextField>
          <TextField label="Status" select value={statuses} sx={{ minWidth: 220 }} InputLabelProps={{ shrink: true }}
            SelectProps={{ multiple: true, displayEmpty: true, renderValue: (v) => ((v as string[]).length ? (v as string[]).map((s) => STATUS_LABEL[s as InterviewStatus] ?? s).join(', ') : 'Any status') }}
            onChange={(e) => { const v = e.target.value as unknown as string[] | string; onChange({ status: (Array.isArray(v) ? v : v.split(',')).join(',') }); }}>
            {ALL_STATUSES.map((s) => (
              <MenuItem key={s} value={s}><Checkbox checked={statuses.includes(s)} tabIndex={-1} disableRipple /><ListItemText primary={STATUS_LABEL[s]} /></MenuItem>
            ))}
          </TextField>
          <TextField label="Search name or reference" value={text} onChange={(e) => setText(e.target.value)} sx={{ minWidth: 220 }} />
        </Stack>
        {anyFilter && <Box><Button size="small" onClick={onClear} sx={{ minHeight: 44 }}>Clear filters</Button></Box>}
      </Stack>
    </Paper>
  );
}
