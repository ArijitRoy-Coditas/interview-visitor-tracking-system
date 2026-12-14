import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  Alert, Box, Button, Chip, CircularProgress, Dialog, DialogActions, DialogContent, DialogTitle, MenuItem, Paper, Stack, Table, TableBody,
  TableCell, TableContainer, TableHead, TableRow, TextField, Typography,
} from '@mui/material';
import AddIcon from '@mui/icons-material/Add';
import CheckCircleIcon from '@mui/icons-material/CheckCircle';
import PauseCircleIcon from '@mui/icons-material/PauseCircle';
import LockIcon from '@mui/icons-material/Lock';
import { api } from '../../api';
import { useAuth } from '../../auth/AuthContext';
import ConfirmDialog from '../../components/ConfirmDialog';
import ErrorNote from '../../components/ErrorNote';
import { useDebounced } from '../../components/useDebounced';
import type { Role } from '../../types';

export interface AdminUser {
  id: string;
  name: string;
  email: string;
  phone: string | null;
  role: Role;
  active: boolean;
  locked: boolean;
  mustChangePassword: boolean;
  lastLoginAt: string | null;
  createdAt: string;
  version: number;
}

const ROLES: Role[] = ['ADMIN', 'GUARD', 'INTERVIEWER'];
export const ROLE_LABEL: Record<Role, string> = { ADMIN: 'Admin', GUARD: 'Guard', INTERVIEWER: 'Interviewer' };
const MIN_TARGET = { minHeight: 44, minWidth: 44 };

const EMAIL_RE = /^[^@\s]+@[^@\s]+\.[^@\s]+$/;

type Dialogs =
  | { kind: 'create' }
  | { kind: 'edit'; user: AdminUser }
  | { kind: 'toggle'; user: AdminUser }
  | null;

function UserFormDialog({ mode, user, onClose, onDone }: { mode: 'create' | 'edit'; user?: AdminUser; onClose: () => void; onDone: (msg: string) => void }) {
  const qc = useQueryClient();
  const [name, setName] = useState(user?.name ?? '');
  const [email, setEmail] = useState(user?.email ?? '');
  const [phone, setPhone] = useState(user?.phone ?? '');
  const [role, setRole] = useState<Role>(user?.role ?? 'GUARD');
  const [touched, setTouched] = useState(false);

  const nameErr = name.trim() === '' ? 'Name is required.' : name.length > 100 ? 'At most 100 characters.' : '';
  const emailErr = mode === 'edit' ? '' : email.trim() === '' ? 'Email is required.' : !EMAIL_RE.test(email.trim()) ? 'Enter a valid email address.' : '';
  const phoneErr = phone.length > 30 ? 'At most 30 characters.' : '';

  const save = useMutation({
    mutationFn: () => mode === 'create'
      ? api<AdminUser>('POST', '/api/admin/users', { name: name.trim(), email: email.trim(), phone: phone.trim() || null, role })
      : api<AdminUser>('PATCH', `/api/admin/users/${user!.id}`, { name: name.trim(), phone: phone.trim() || null, role }),
    onSuccess: (u) => {
      qc.invalidateQueries({ queryKey: ['admin-users'] });
      onDone(mode === 'create' ? `User created: invitation sent to ${u.email}.` : `${u.name} was updated.`);
    },
  });

  const submit = (e: React.FormEvent) => {
    e.preventDefault();
    setTouched(true);
    if (nameErr || emailErr || phoneErr) return;
    save.mutate();
  };

  return (
    <Dialog open onClose={save.isPending ? undefined : onClose} aria-labelledby="user-form-title" maxWidth="sm" fullWidth>
      <form onSubmit={submit} noValidate>
        <DialogTitle id="user-form-title">{mode === 'create' ? 'New user' : 'Edit user'}</DialogTitle>
        <DialogContent>
          <Stack spacing={2} sx={{ pt: 1 }}>
            <TextField label="Name" value={name} onChange={(e) => setName(e.target.value)} required autoFocus
              error={touched && !!nameErr} helperText={touched ? nameErr : ''} />
            <TextField label="Email" type="email" value={email} onChange={(e) => setEmail(e.target.value)} required disabled={mode === 'edit'}
              error={touched && !!emailErr} helperText={mode === 'edit' ? 'The email cannot be changed.' : touched ? emailErr : 'An invitation to set a password is sent here.'} />
            <TextField label="Phone" value={phone} onChange={(e) => setPhone(e.target.value)} error={touched && !!phoneErr} helperText={touched ? phoneErr : ''} />
            <TextField label="Role" select value={role} onChange={(e) => setRole(e.target.value as Role)} required>
              {ROLES.map((r) => <MenuItem key={r} value={r}>{ROLE_LABEL[r]}</MenuItem>)}
            </TextField>
            <ErrorNote error={save.error} />
          </Stack>
        </DialogContent>
        <DialogActions sx={{ px: 3, pb: 2 }}>
          <Button onClick={onClose} disabled={save.isPending} sx={MIN_TARGET}>Cancel</Button>
          <Button type="submit" variant="contained" disabled={save.isPending} sx={MIN_TARGET}>{mode === 'create' ? 'Create user' : 'Save changes'}</Button>
        </DialogActions>
      </form>
    </Dialog>
  );
}

export default function UsersPage() {
  const { user: me } = useAuth();
  const qc = useQueryClient();
  const [role, setRole] = useState('');
  const [active, setActive] = useState('');
  const [search, setSearch] = useState('');
  const q = useDebounced(search.trim());
  const [dialog, setDialog] = useState<Dialogs>(null);
  const [notice, setNotice] = useState<{ severity: 'success' | 'error'; text: string } | null>(null);

  const params = new URLSearchParams();
  if (role) params.set('role', role);
  if (active) params.set('active', active);
  if (q) params.set('q', q);
  const qs = params.toString();

  const users = useQuery({ queryKey: ['admin-users', role, active, q], queryFn: () => api<AdminUser[]>('GET', `/api/admin/users${qs ? `?${qs}` : ''}`) });

  const refresh = () => qc.invalidateQueries({ queryKey: ['admin-users'] });
  const toggle = useMutation({
    mutationFn: (u: AdminUser) => api<AdminUser>('POST', `/api/admin/users/${u.id}/${u.active ? 'deactivate' : 'activate'}`),
    onSuccess: (u) => { refresh(); setDialog(null); setNotice({ severity: 'success', text: `${u.name} is now ${u.active ? 'active' : 'deactivated'}.` }); },
  });
  const unlock = useMutation({
    mutationFn: (u: AdminUser) => api<AdminUser>('POST', `/api/admin/users/${u.id}/unlock`),
    onSuccess: (u) => { refresh(); setNotice({ severity: 'success', text: `${u.name} was unlocked.` }); },
    onError: (e: Error) => setNotice({ severity: 'error', text: e.message }),
  });
  const resend = useMutation({
    mutationFn: (u: AdminUser) => api<{ sent: boolean }>('POST', `/api/admin/users/${u.id}/resend-invite`),
    onSuccess: (_r, u) => setNotice({ severity: 'success', text: `Invitation sent again to ${u.email}.` }),
    onError: (e: Error) => setNotice({ severity: 'error', text: e.message }),
  });

  const closeDialog = () => { setDialog(null); toggle.reset(); };
  const done = (text: string) => { setDialog(null); setNotice({ severity: 'success', text }); };

  return (
    <Stack spacing={2}>
      <Box sx={{ display: 'flex', alignItems: 'center', gap: 2, flexWrap: 'wrap' }}>
        <Typography variant="h5" component="h1" sx={{ flexGrow: 1 }}>Users</Typography>
        <Button variant="contained" startIcon={<AddIcon />} onClick={() => setDialog({ kind: 'create' })} sx={MIN_TARGET}>New user</Button>
      </Box>

      {notice && <Alert severity={notice.severity} role={notice.severity === 'error' ? 'alert' : 'status'} onClose={() => setNotice(null)}>{notice.text}</Alert>}

      <Paper variant="outlined" sx={{ p: 2 }} component="form" role="search" aria-label="Filter users" onSubmit={(e: React.FormEvent) => e.preventDefault()}>
        <Stack direction={{ xs: 'column', sm: 'row' }} spacing={2}>
          <TextField label="Search name or email" type="search" value={search} onChange={(e) => setSearch(e.target.value)} sx={{ flexGrow: 1 }} />
          <TextField label="Role" select value={role} onChange={(e) => setRole(e.target.value)} sx={{ minWidth: 160 }}>
            <MenuItem value="">All roles</MenuItem>
            {ROLES.map((r) => <MenuItem key={r} value={r}>{ROLE_LABEL[r]}</MenuItem>)}
          </TextField>
          <TextField label="Status" select value={active} onChange={(e) => setActive(e.target.value)} sx={{ minWidth: 160 }}>
            <MenuItem value="">All</MenuItem>
            <MenuItem value="true">Active</MenuItem>
            <MenuItem value="false">Deactivated</MenuItem>
          </TextField>
        </Stack>
      </Paper>

      {users.isError && <ErrorNote error={users.error} onRetry={() => users.refetch()} />}
      {users.isPending && <Box sx={{ display: 'flex', justifyContent: 'center', p: 4 }}><CircularProgress aria-label="Loading users" /></Box>}
      {users.data && users.data.length === 0 && <Alert severity="info">No users match these filters.</Alert>}
      {users.data && users.data.length > 0 && (
        <TableContainer component={Paper} variant="outlined" sx={{ overflowX: 'auto' }}>
          <Table aria-label="Users">
            <TableHead>
              <TableRow>
                <TableCell>Name</TableCell><TableCell>Email</TableCell><TableCell>Phone</TableCell><TableCell>Role</TableCell>
                <TableCell>Status</TableCell><TableCell>Last login</TableCell><TableCell>Actions</TableCell>
              </TableRow>
            </TableHead>
            <TableBody>
              {users.data.map((u) => (
                <TableRow key={u.id} hover>
                  <TableCell component="th" scope="row">{u.name}</TableCell>
                  <TableCell>{u.email}</TableCell>
                  <TableCell>{u.phone ?? ''}</TableCell>
                  <TableCell>{ROLE_LABEL[u.role]}</TableCell>
                  <TableCell>
                    <Stack direction="row" spacing={0.5} useFlexGap flexWrap="wrap">
                      {u.active
                        ? <Chip size="small" color="success" variant="outlined" icon={<CheckCircleIcon />} label="Active" />
                        : <Chip size="small" color="default" icon={<PauseCircleIcon />} label="Deactivated" />}
                      {u.locked && <Chip size="small" color="error" icon={<LockIcon />} label="Locked" />}
                      {u.mustChangePassword && <Chip size="small" variant="outlined" label="Invite pending" />}
                    </Stack>
                  </TableCell>
                  <TableCell>{u.lastLoginAt ? new Date(u.lastLoginAt).toLocaleString() : 'Never'}</TableCell>
                  <TableCell>
                    <Stack direction="row" spacing={0.5} useFlexGap flexWrap="wrap">
                      <Button size="small" sx={MIN_TARGET} onClick={() => setDialog({ kind: 'edit', user: u })} aria-label={`Edit ${u.name}`}>Edit</Button>
                      {u.locked && <Button size="small" sx={MIN_TARGET} onClick={() => unlock.mutate(u)} disabled={unlock.isPending} aria-label={`Unlock ${u.name}`}>Unlock</Button>}
                      {u.mustChangePassword && u.active && (
                        <Button size="small" sx={MIN_TARGET} onClick={() => resend.mutate(u)} disabled={resend.isPending} aria-label={`Resend invite to ${u.name}`}>Resend invite</Button>
                      )}
                      {!(u.active && u.id === me?.id) && (
                        <Button size="small" sx={MIN_TARGET} color={u.active ? 'error' : 'primary'} onClick={() => setDialog({ kind: 'toggle', user: u })}
                          aria-label={`${u.active ? 'Deactivate' : 'Activate'} ${u.name}`}>{u.active ? 'Deactivate' : 'Activate'}</Button>
                      )}
                    </Stack>
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        </TableContainer>
      )}

      {dialog?.kind === 'create' && <UserFormDialog mode="create" onClose={closeDialog} onDone={done} />}
      {dialog?.kind === 'edit' && <UserFormDialog mode="edit" user={dialog.user} onClose={closeDialog} onDone={done} />}
      {dialog?.kind === 'toggle' && (
        <ConfirmDialog open title={dialog.user.active ? `Deactivate ${dialog.user.name}?` : `Activate ${dialog.user.name}?`}
          confirmLabel={dialog.user.active ? 'Deactivate' : 'Activate'} danger={dialog.user.active}
          busy={toggle.isPending} error={toggle.error} onClose={closeDialog} onConfirm={() => toggle.mutate(dialog.user)}>
          {dialog.user.active ? 'They will be signed out and will no longer be able to log in. Their history is kept.' : 'They will be able to log in again.'}
        </ConfirmDialog>
      )}
    </Stack>
  );
}
