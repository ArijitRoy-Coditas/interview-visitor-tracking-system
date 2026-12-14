import { useState, type FormEvent } from 'react';
import { Link as RouterLink, useParams } from 'react-router-dom';
import { Alert, Button, Link, Stack, TextField, Typography } from '@mui/material';
import { api, ApiError } from '../api';
import AuthLayout from '../components/AuthLayout';
import { PASSWORD_HINT, passwordProblem } from './passwordRules';

/** Used by invite links and password-reset links alike: /set-password/:token -> POST /api/auth/reset-password. */
export default function SetPasswordPage() {
  const { token = '' } = useParams();
  const [password, setPassword] = useState('');
  const [confirm, setConfirm] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [tokenDead, setTokenDead] = useState(false);
  const [done, setDone] = useState(false);
  const [busy, setBusy] = useState(false);

  async function submit(e: FormEvent) {
    e.preventDefault();
    const problem = passwordProblem(password, confirm);
    if (problem) { setError(problem); return; }
    setBusy(true);
    setError(null);
    try {
      await api('POST', '/api/auth/reset-password', { token, newPassword: password });
      setDone(true);
    } catch (err) {
      if (err instanceof ApiError && err.code === 'TOKEN_INVALID') setTokenDead(true);
      else setError(err instanceof ApiError ? err.message : 'Something went wrong. Please try again.');
    } finally { setBusy(false); }
  }

  if (done) {
    return (
      <AuthLayout title="Password saved">
        <Stack spacing={2}>
          <Alert severity="success">Your password has been set. You can log in now.</Alert>
          <Button component={RouterLink} to="/login" variant="contained" size="large" sx={{ minHeight: 48 }}>Go to log in</Button>
        </Stack>
      </AuthLayout>
    );
  }
  if (tokenDead) {
    return (
      <AuthLayout title="Link not valid">
        <Stack spacing={2}>
          <Alert severity="warning">This link is not valid any more (already used or expired).</Alert>
          <Typography variant="body2">Request a new one, or ask an Admin to resend your invitation.</Typography>
          <Link component={RouterLink} to="/forgot-password">Request a new link</Link>
        </Stack>
      </AuthLayout>
    );
  }
  return (
    <AuthLayout title="Choose your password">
      <form onSubmit={submit} noValidate>
        <Stack spacing={2}>
          <Typography variant="body2">{PASSWORD_HINT}</Typography>
          {error && <Alert severity="error" role="alert">{error}</Alert>}
          <TextField label="New password" type="password" autoComplete="new-password" autoFocus required value={password} onChange={(e) => setPassword(e.target.value)} />
          <TextField label="Repeat the new password" type="password" autoComplete="new-password" required value={confirm} onChange={(e) => setConfirm(e.target.value)} />
          <Button type="submit" variant="contained" size="large" disabled={busy || !password || !confirm} sx={{ minHeight: 48 }}>Save password</Button>
        </Stack>
      </form>
    </AuthLayout>
  );
}
