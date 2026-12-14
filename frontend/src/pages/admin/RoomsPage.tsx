import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  Alert, Box, Button, Chip, CircularProgress, Dialog, DialogActions, DialogContent, DialogTitle, Paper, Stack, Table, TableBody, TableCell,
  TableContainer, TableHead, TableRow, TextField, Typography,
} from '@mui/material';
import AddIcon from '@mui/icons-material/Add';
import CheckCircleIcon from '@mui/icons-material/CheckCircle';
import PauseCircleIcon from '@mui/icons-material/PauseCircle';
import MeetingRoomIcon from '@mui/icons-material/MeetingRoom';
import { api } from '../../api';
import ConfirmDialog from '../../components/ConfirmDialog';
import ErrorNote from '../../components/ErrorNote';

export interface AdminRoom {
  id: string;
  name: string;
  locationNote: string;
  active: boolean;
  occupiedBy: number;
}

const MIN_TARGET = { minHeight: 44, minWidth: 44 };

function RoomFormDialog({ room, onClose, onDone }: { room?: AdminRoom; onClose: () => void; onDone: (msg: string) => void }) {
  const qc = useQueryClient();
  const [name, setName] = useState(room?.name ?? '');
  const [note, setNote] = useState(room?.locationNote ?? '');
  const [touched, setTouched] = useState(false);
  const nameErr = name.trim() === '' ? 'Room name is required.' : name.trim().length > 80 ? 'At most 80 characters.' : '';
  const noteErr = note.length > 200 ? 'At most 200 characters.' : '';

  const save = useMutation({
    mutationFn: () => {
      const body = { name: name.trim(), locationNote: note.trim() };
      return room ? api('PATCH', `/api/admin/rooms/${room.id}`, body) : api('POST', '/api/admin/rooms', body);
    },
    onSuccess: () => { qc.invalidateQueries({ queryKey: ['admin-rooms'] }); onDone(room ? `Room "${name.trim()}" was updated.` : `Room "${name.trim()}" was created.`); },
  });

  const submit = (e: React.FormEvent) => {
    e.preventDefault();
    setTouched(true);
    if (nameErr || noteErr) return;
    save.mutate();
  };

  return (
    <Dialog open onClose={save.isPending ? undefined : onClose} aria-labelledby="room-form-title" maxWidth="sm" fullWidth>
      <form onSubmit={submit} noValidate>
        <DialogTitle id="room-form-title">{room ? 'Edit room' : 'New room'}</DialogTitle>
        <DialogContent>
          <Stack spacing={2} sx={{ pt: 1 }}>
            <TextField label="Room name" value={name} onChange={(e) => setName(e.target.value)} required autoFocus error={touched && !!nameErr} helperText={touched ? nameErr : ''} />
            <TextField label="Location note" value={note} onChange={(e) => setNote(e.target.value)} error={!!noteErr} helperText={noteErr || 'Optional, e.g. "2nd floor, east wing".'} />
            <ErrorNote error={save.error} />
          </Stack>
        </DialogContent>
        <DialogActions sx={{ px: 3, pb: 2 }}>
          <Button onClick={onClose} disabled={save.isPending} sx={MIN_TARGET}>Cancel</Button>
          <Button type="submit" variant="contained" disabled={save.isPending} sx={MIN_TARGET}>{room ? 'Save changes' : 'Create room'}</Button>
        </DialogActions>
      </form>
    </Dialog>
  );
}

type Dialogs = { kind: 'form'; room?: AdminRoom } | { kind: 'toggle'; room: AdminRoom } | null;

export default function RoomsPage() {
  const qc = useQueryClient();
  const [dialog, setDialog] = useState<Dialogs>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const rooms = useQuery({ queryKey: ['admin-rooms'], queryFn: () => api<AdminRoom[]>('GET', '/api/admin/rooms') });

  const toggle = useMutation({
    mutationFn: (r: AdminRoom) => api('POST', `/api/admin/rooms/${r.id}/${r.active ? 'deactivate' : 'activate'}`),
    onSuccess: (_x, r) => { qc.invalidateQueries({ queryKey: ['admin-rooms'] }); setDialog(null); setNotice(`Room "${r.name}" was ${r.active ? 'deactivated' : 'activated'}.`); },
  });
  const close = () => { setDialog(null); toggle.reset(); };

  return (
    <Stack spacing={2}>
      <Box sx={{ display: 'flex', alignItems: 'center', gap: 2, flexWrap: 'wrap' }}>
        <Typography variant="h5" component="h1" sx={{ flexGrow: 1 }}>Rooms</Typography>
        <Button variant="contained" startIcon={<AddIcon />} onClick={() => setDialog({ kind: 'form' })} sx={MIN_TARGET}>New room</Button>
      </Box>
      {notice && <Alert severity="success" role="status" onClose={() => setNotice(null)}>{notice}</Alert>}
      {rooms.isError && <ErrorNote error={rooms.error} onRetry={() => rooms.refetch()} />}
      {rooms.isPending && <Box sx={{ display: 'flex', justifyContent: 'center', p: 4 }}><CircularProgress aria-label="Loading rooms" /></Box>}
      {rooms.data && rooms.data.length === 0 && <Alert severity="info">No rooms yet. Create the first one so guards can pick it at check-in.</Alert>}
      {rooms.data && rooms.data.length > 0 && (
        <TableContainer component={Paper} variant="outlined" sx={{ overflowX: 'auto' }}>
          <Table aria-label="Rooms">
            <TableHead>
              <TableRow><TableCell>Name</TableCell><TableCell>Location note</TableCell><TableCell>Status</TableCell><TableCell>In use now</TableCell><TableCell>Actions</TableCell></TableRow>
            </TableHead>
            <TableBody>
              {rooms.data.map((r) => (
                <TableRow key={r.id} hover>
                  <TableCell component="th" scope="row">{r.name}</TableCell>
                  <TableCell>{r.locationNote}</TableCell>
                  <TableCell>
                    {r.active
                      ? <Chip size="small" color="success" variant="outlined" icon={<CheckCircleIcon />} label="Active" />
                      : <Chip size="small" icon={<PauseCircleIcon />} label="Inactive" />}
                  </TableCell>
                  <TableCell>
                    {r.occupiedBy > 0
                      ? <Chip size="small" color="warning" icon={<MeetingRoomIcon />} label={`${r.occupiedBy} in use`} />
                      : <Typography variant="body2" color="text.secondary">Free</Typography>}
                  </TableCell>
                  <TableCell>
                    <Stack direction="row" spacing={0.5}>
                      <Button size="small" sx={MIN_TARGET} onClick={() => setDialog({ kind: 'form', room: r })} aria-label={`Edit ${r.name}`}>Edit</Button>
                      <Button size="small" sx={MIN_TARGET} color={r.active ? 'error' : 'primary'} onClick={() => setDialog({ kind: 'toggle', room: r })}
                        aria-label={`${r.active ? 'Deactivate' : 'Activate'} ${r.name}`}>{r.active ? 'Deactivate' : 'Activate'}</Button>
                    </Stack>
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        </TableContainer>
      )}

      {dialog?.kind === 'form' && <RoomFormDialog room={dialog.room} onClose={close} onDone={(m) => { setDialog(null); setNotice(m); }} />}
      {dialog?.kind === 'toggle' && (
        <ConfirmDialog open title={`${dialog.room.active ? 'Deactivate' : 'Activate'} room "${dialog.room.name}"?`} confirmLabel={dialog.room.active ? 'Deactivate' : 'Activate'}
          danger={dialog.room.active} busy={toggle.isPending} error={toggle.error} onClose={close} onConfirm={() => toggle.mutate(dialog.room)}>
          {dialog.room.active
            ? `Guards will no longer be able to pick this room at check-in.${dialog.room.occupiedBy > 0 ? ` ${dialog.room.occupiedBy} interview(s) currently use it and are not affected.` : ''}`
            : 'Guards will be able to pick this room at check-in again.'}
        </ConfirmDialog>
      )}
    </Stack>
  );
}
