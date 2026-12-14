import { useRef, useState, type ReactNode } from 'react';
import { Link as RouterLink } from 'react-router-dom';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  Alert, Box, Button, Checkbox, CircularProgress, Dialog, DialogActions, DialogContent, DialogContentText, DialogTitle,
  FormControl, FormControlLabel, FormHelperText, Paper, Stack, TextField, Typography,
} from '@mui/material';
import { api, ApiError } from '../../api';
import { apiForm, ApiFormError } from '../../apiForm';
import CameraCapture from '../../components/CameraCapture';
import type { InterviewCard } from '../../types';
import {
  buildBody, buildFormData, emptyValues, ID_TYPES, MAX_MINUTES, MIN_MINUTES, newRequestId, validateCheckIn,
  type CheckInValues, type Errors, type FieldKey,
} from './checkInForm';
import { clockTime, usePublicSettings, type Lookup, type RoomLookup } from './guardData';

type FormProblem = { message: string; network: boolean };

const NEEDED_LABEL: Record<FieldKey, string> = {
  fullName: 'full name', phone: 'phone', email: 'email', position: 'position', idProofType: 'ID type', idProofNumber: 'ID number',
  interviewerId: 'interviewer', roomId: 'room', allottedMinutes: 'allotted minutes', noticeAcknowledged: '“Candidate has been informed”', photo: 'photo',
};

export default function CheckInPage() {
  const qc = useQueryClient();
  const settings = usePublicSettings();
  const interviewers = useQuery({ queryKey: ['lookups', 'interviewers'], queryFn: () => api<Lookup[]>('GET', '/api/lookups/interviewers'), refetchOnMount: 'always' });
  const rooms = useQuery({ queryKey: ['lookups', 'rooms'], queryFn: () => api<RoomLookup[]>('GET', '/api/lookups/rooms'), refetchOnMount: 'always' });

  const [form, setForm] = useState<Omit<CheckInValues, 'hasPhoto' | 'allottedMinutes'>>(() => {
    const { hasPhoto: _h, allottedMinutes: _a, ...rest } = emptyValues();
    return rest;
  });
  const [minutesInput, setMinutesInput] = useState<string | null>(null); // null = "use the default from settings"
  const [photo, setPhoto] = useState<Blob | null>(null);
  const [touched, setTouched] = useState<Partial<Record<FieldKey, boolean>>>({});
  const [serverErrors, setServerErrors] = useState<Errors>({});
  const [problem, setProblem] = useState<FormProblem | null>(null);
  const [confirmRoom, setConfirmRoom] = useState<string | null>(null);
  const [done, setDone] = useState<InterviewCard | null>(null);
  // One id per form fill: reused by every retry (that is what makes retries idempotent), renewed only after success/reset.
  const requestId = useRef(newRequestId());

  const defaultMinutes = settings.data?.defaultInterviewMinutes;
  const minutes = minutesInput ?? (defaultMinutes !== undefined ? String(defaultMinutes) : '');
  const values: CheckInValues = { ...form, allottedMinutes: minutes, hasPhoto: photo !== null };
  const errors = validateCheckIn(values);
  const missing = (Object.keys(errors) as FieldKey[]).map((k) => NEEDED_LABEL[k]);

  const set = <K extends keyof typeof form>(k: K, v: (typeof form)[K]) => {
    setForm((f) => ({ ...f, [k]: v }));
    setServerErrors((s) => ({ ...s, [k]: undefined }));
  };
  const touch = (k: FieldKey) => () => setTouched((t) => ({ ...t, [k]: true }));
  const shown = (k: FieldKey): string | undefined => serverErrors[k] ?? (touched[k] ? errors[k] : undefined);

  const mutation = useMutation<InterviewCard, Error, boolean>({
    mutationFn: (confirmRoomConflict) => apiForm<InterviewCard>('/api/guard/check-ins', buildFormData(buildBody(values, requestId.current, confirmRoomConflict), photo as Blob)),
    onMutate: () => { setProblem(null); setServerErrors({}); },
    onSuccess: (card) => {
      setDone(card);
      setConfirmRoom(null);
      void qc.invalidateQueries({ queryKey: ['live'] });
      void qc.invalidateQueries({ queryKey: ['lookups', 'rooms'] });
    },
    onError: (e) => handleError(e),
  });

  function handleError(e: Error) {
    setConfirmRoom(null);
    if (!(e instanceof ApiError)) {
      setProblem({ network: true, message: 'Could not reach the server. Your details and photo are kept. Press “Retry save” — it is safe, the same request id is used so no duplicate is created.' });
      return;
    }
    const fieldErrors: Errors = {};
    const fields = e instanceof ApiFormError ? e.fields : {};
    for (const [k, m] of Object.entries(fields)) fieldErrors[k as FieldKey] = m;
    switch (e.code) {
      case 'ROOM_OCCUPIED': setConfirmRoom(e.message); void rooms.refetch(); return;
      case 'ROOM_BLOCKED': fieldErrors.roomId = e.message; void rooms.refetch(); break;
      case 'ROOM_INACTIVE': fieldErrors.roomId = e.message; void rooms.refetch(); break;
      case 'INTERVIEWER_INACTIVE': fieldErrors.interviewerId = e.message; void interviewers.refetch(); break;
      case 'PHONE_INVALID': fieldErrors.phone = e.message; break;
      case 'ID_TYPE_INVALID': fieldErrors.idProofType = e.message; break;
      case 'MINUTES_INVALID': fieldErrors.allottedMinutes = e.message; break;
      case 'NOTICE_REQUIRED': fieldErrors.noticeAcknowledged = e.message; break;
      default:
        if (e.code.startsWith('PHOTO_')) fieldErrors.photo = e.message;
    }
    setServerErrors(fieldErrors);
    // DUPLICATE_CANDIDATE (names the existing visit) and anything else: a visible alert as well
    setProblem({ network: false, message: e.message });
  }

  function reset() {
    const { hasPhoto: _h, allottedMinutes: _a, ...rest } = emptyValues();
    setForm(rest);
    setMinutesInput(null);
    setPhoto(null);
    setTouched({});
    setServerErrors({});
    setProblem(null);
    setDone(null);
    mutation.reset();
    requestId.current = newRequestId(); // fresh id for the next candidate
  }

  if (done) return <Confirmation card={done} timeZone={settings.data?.companyTimezone} onAnother={reset} />;

  const selectedRoom = rooms.data?.find((r) => r.id === form.roomId);
  const blockMode = settings.data?.roomDoubleBooking === 'BLOCK';
  const canSave = missing.length === 0 && !mutation.isPending;

  return (
    <Box component="form" noValidate aria-labelledby="checkin-title"
      onSubmit={(e) => { e.preventDefault(); if (canSave) mutation.mutate(false); }}
      sx={{ maxWidth: 900, mx: 'auto' }}>
      <Typography id="checkin-title" variant="h5" component="h1" gutterBottom>New check-in</Typography>

      {problem && (
        <Alert severity="error" role="alert" sx={{ mb: 2 }}>
          {problem.message}
        </Alert>
      )}
      {(interviewers.isError || rooms.isError || settings.isError) && (
        <Alert severity="error" role="alert" sx={{ mb: 2 }}>Could not load the interviewer, room or settings lists. Reload the page to try again.</Alert>
      )}

      <Paper sx={{ p: { xs: 2, sm: 3 }, mb: 2 }}>
        <CameraCapture value={photo} onChange={(p) => { setPhoto(p); setServerErrors((s) => ({ ...s, photo: undefined })); }} error={serverErrors.photo ?? null} />
      </Paper>

      <Paper sx={{ p: { xs: 2, sm: 3 } }}>
        <Box sx={{ display: 'grid', gap: 2, gridTemplateColumns: { xs: '1fr', md: '1fr 1fr' } }}>
          <TextField label="Full name" required autoComplete="off" value={form.fullName} onChange={(e) => set('fullName', e.target.value)} onBlur={touch('fullName')}
            error={!!shown('fullName')} helperText={shown('fullName')} slotProps={{ htmlInput: { maxLength: 100 } }} />
          <TextField label="Phone" required type="tel" autoComplete="off" value={form.phone} onChange={(e) => set('phone', e.target.value)} onBlur={touch('phone')}
            error={!!shown('phone')} helperText={shown('phone') ?? '7 to 15 digits, optional + at the start, e.g. +919800000000'} slotProps={{ htmlInput: { maxLength: 30, inputMode: 'tel' } }} />
          <TextField label="Email" required type="email" autoComplete="off" value={form.email} onChange={(e) => set('email', e.target.value)} onBlur={touch('email')}
            error={!!shown('email')} helperText={shown('email')} slotProps={{ htmlInput: { maxLength: 200 } }} />
          <TextField label="Position" required autoComplete="off" value={form.position} onChange={(e) => set('position', e.target.value)} onBlur={touch('position')}
            error={!!shown('position')} helperText={shown('position')} slotProps={{ htmlInput: { maxLength: 100 } }} />
          <TextField select label="ID proof type" value={form.idProofType} onChange={(e) => set('idProofType', e.target.value)}
            error={!!shown('idProofType')} helperText={shown('idProofType') ?? 'Optional'} slotProps={{ select: { native: true }, inputLabel: { shrink: true } }}>
            <option value="">None</option>
            {ID_TYPES.map((t) => <option key={t.value} value={t.value}>{t.label}</option>)}
          </TextField>
          <TextField label="ID number" autoComplete="off" value={form.idProofNumber} onChange={(e) => set('idProofNumber', e.target.value)} onBlur={touch('idProofNumber')}
            error={!!shown('idProofNumber')} helperText={shown('idProofNumber') ?? 'Optional. Stored encrypted; only the last 4 characters are ever shown.'} slotProps={{ htmlInput: { maxLength: 50 } }} />
          <TextField select label="Interviewer" required value={form.interviewerId} onChange={(e) => set('interviewerId', e.target.value)} onBlur={touch('interviewerId')}
            error={!!shown('interviewerId')} helperText={shown('interviewerId') ?? (interviewers.isLoading ? 'Loading…' : undefined)} slotProps={{ select: { native: true }, inputLabel: { shrink: true } }}>
            <option value="">Choose an interviewer</option>
            {interviewers.data?.map((i) => <option key={i.id} value={i.id}>{i.name}</option>)}
          </TextField>
          <TextField select label="Room" required value={form.roomId} onChange={(e) => set('roomId', e.target.value)} onBlur={touch('roomId')}
            error={!!shown('roomId')}
            helperText={shown('roomId') ?? (selectedRoom && selectedRoom.occupiedBy > 0
              ? (blockMode ? 'This room is in use and double-booking is not allowed.' : 'This room is in use right now. You will be asked to confirm.')
              : (rooms.isLoading ? 'Loading…' : undefined))}
            slotProps={{ select: { native: true }, inputLabel: { shrink: true } }}>
            <option value="">Choose a room</option>
            {rooms.data?.map((r) => (
              <option key={r.id} value={r.id} disabled={blockMode && r.occupiedBy > 0}>{r.name}{r.occupiedBy > 0 ? ' (in use)' : ''}</option>
            ))}
          </TextField>
          <TextField label="Allotted minutes" required type="number" value={minutes} onChange={(e) => { setMinutesInput(e.target.value); setServerErrors((s) => ({ ...s, allottedMinutes: undefined })); }}
            onBlur={touch('allottedMinutes')} error={!!shown('allottedMinutes')}
            helperText={shown('allottedMinutes') ?? `${MIN_MINUTES} to ${MAX_MINUTES}${defaultMinutes !== undefined ? `, default ${defaultMinutes}` : ''}`}
            slotProps={{ htmlInput: { min: MIN_MINUTES, max: MAX_MINUTES, inputMode: 'numeric' } }} />
        </Box>

        <Box sx={{ mt: 3 }}>
          <Typography variant="body2" color="text.secondary" id="consent-line">
            Photo and details are kept for {settings.data ? settings.data.retentionDays : '…'} days for security and attendance purposes.
          </Typography>
          <FormControl error={!!shown('noticeAcknowledged')} required>
            <FormControlLabel
              control={<Checkbox checked={form.noticeAcknowledged} onChange={(e) => { set('noticeAcknowledged', e.target.checked); setTouched((t) => ({ ...t, noticeAcknowledged: true })); }}
                slotProps={{ input: { 'aria-describedby': 'consent-line' } }} />}
              label="Candidate has been informed" sx={{ minHeight: 48 }} />
            {shown('noticeAcknowledged') && <FormHelperText>{shown('noticeAcknowledged')}</FormHelperText>}
          </FormControl>
        </Box>

        <Stack direction={{ xs: 'column', sm: 'row' }} spacing={2} alignItems={{ sm: 'center' }} sx={{ mt: 2 }}>
          <Button type="submit" variant="contained" size="large" disabled={!canSave} sx={{ minHeight: 52, minWidth: 180 }}
            startIcon={mutation.isPending ? <CircularProgress size={18} color="inherit" aria-hidden /> : undefined}>
            {mutation.isPending ? 'Saving…' : problem?.network ? 'Retry save' : 'Save check-in'}
          </Button>
          <Button component={RouterLink} to="/guard" sx={{ minHeight: 48 }}>Cancel</Button>
          {missing.length > 0 && <Typography variant="body2" color="text.secondary" role="status">Still needed: {missing.join(', ')}.</Typography>}
        </Stack>
      </Paper>

      <Dialog open={confirmRoom !== null} onClose={() => setConfirmRoom(null)} aria-labelledby="room-confirm-title">
        <DialogTitle id="room-confirm-title">This room is in use — check in anyway?</DialogTitle>
        <DialogContent><DialogContentText>{confirmRoom}</DialogContentText></DialogContent>
        <DialogActions>
          <Button onClick={() => setConfirmRoom(null)} autoFocus sx={{ minHeight: 48 }}>Cancel</Button>
          <Button variant="contained" onClick={() => mutation.mutate(true)} disabled={mutation.isPending} sx={{ minHeight: 48 }}>Check in anyway</Button>
        </DialogActions>
      </Dialog>
    </Box>
  );
}

function Row({ label, children }: { label: string; children: ReactNode }) {
  return (
    <Stack direction="row" spacing={2}><Typography color="text.secondary" sx={{ minWidth: 110 }}>{label}</Typography><Typography fontWeight={600}>{children}</Typography></Stack>
  );
}

function Confirmation({ card, timeZone, onAnother }: { card: InterviewCard; timeZone?: string; onAnother: () => void }) {
  return (
    <Paper sx={{ p: { xs: 2, sm: 3 }, maxWidth: 560, mx: 'auto' }}>
      <Alert severity="success" role="status" sx={{ mb: 2 }}>Checked in. The interview clock is running.</Alert>
      <Stack spacing={2} alignItems="center">
        {card.photoUrl && <Box component="img" src={card.photoUrl} alt={`Photo of ${card.candidateName}`} sx={{ width: 160, height: 160, objectFit: 'cover', borderRadius: 2 }} />}
        <Stack spacing={0.5} sx={{ width: '100%' }}>
          <Row label="Candidate">{card.candidateName}</Row>
          <Row label="Room">{card.roomName}</Row>
          <Row label="Interviewer">{card.interviewerName}</Row>
          <Row label="Deadline">{clockTime(card.deadlineAt, timeZone)} ({card.allottedMinutes} min)</Row>
          <Row label="Reference">{card.ref}</Row>
        </Stack>
        <Stack direction={{ xs: 'column', sm: 'row' }} spacing={2} sx={{ width: '100%' }}>
          <Button variant="contained" size="large" onClick={onAnother} autoFocus sx={{ minHeight: 52, flex: 1 }}>Check in another</Button>
          <Button variant="outlined" size="large" component={RouterLink} to="/guard" sx={{ minHeight: 52, flex: 1 }}>Back to dashboard</Button>
        </Stack>
      </Stack>
    </Paper>
  );
}
