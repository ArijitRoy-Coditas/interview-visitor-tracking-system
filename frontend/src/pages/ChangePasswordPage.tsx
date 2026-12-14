import { useState, type FormEvent } from 'react';
import { Navigate, useNavigate } from 'react-router-dom';
import { Alert, Button, Stack, TextField, Typography } from '@mui/material';
import { api, ApiError } from '../api';
import { roleHome, useAuth } from '../auth/AuthContext';
import AuthLayout from '../components/AuthLayout';
import type { Me } from '../types';
import { PASSWORD_HINT, passwordProblem } from './passwordRules';

/** Reachable by every logged-in user; forced after the first login with a temporary password. */
export default function ChangePasswordPage() {
  const { user, setUser } = useAuth();
  const nav = useNavigate();
  const [current, setCurrent] = useState('');
  const [password, setPassword] = useState('');
  const [confirm, setConfirm] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  if (user === null) return <Navigate to="/login?next=%2Fchange-password" replace />;
  if (!user) return null;
  const forced = user.mustChangePassword;

  async function submit(e: FormEvent) {
    e.preventDefault();
    const problem = passwordProblem(password, confirm);
    if (problem) { setError(problem); return; }
    setBusy(true);
    setError(null);
    try {
      const me = await api<Me>('POST', '/api/auth/change-password', { currentPassword: current, newPassword: password });
      setUser(me);
      nav(roleHome(me.role), { replace: true });
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Something went wrong. Please try again.');
    } finally { setBusy(false); }
  }

  return (
    <AuthLayout title="Change your password">
      <form onSubmit={submit} noValidate>
        <Stack spacing={2}>
          {forced && <Alert severity="info">You must choose a new password before you can continue.</Alert>}
          <Typography variant="body2">{PASSWORD_HINT}</Typography>
          {error && <Alert severity="error" role="alert">{error}</Alert>}
          <TextField label="Current password" type="password" autoComplete="current-password" autoFocus required value={current} onChange={(e) => setCurrent(e.target.value)} />
          <TextField label="New password" type="password" autoComplete="new-password" required value={password} onChange={(e) => setPassword(e.target.value)} />
          <TextField label="Repeat the new password" type="password" autoComplete="new-password" required value={confirm} onChange={(e) => setConfirm(e.target.value)} />
          <Button type="submit" variant="contained" size="large" disabled={busy || !current || !password || !confirm} sx={{ minHeight: 48 }}>Change password</Button>
          {!forced && <Button onClick={() => nav(-1)}>Cancel</Button>}
        </Stack>
      </form>
    </AuthLayout>
  );
}
