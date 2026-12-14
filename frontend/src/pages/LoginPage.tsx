import { useState, type FormEvent } from 'react';
import { Link as RouterLink, Navigate, useNavigate, useSearchParams } from 'react-router-dom';
import { Alert, Button, Link, Stack, TextField } from '@mui/material';
import { ApiError } from '../api';
import { roleHome, safeNext, useAuth } from '../auth/AuthContext';
import AuthLayout from '../components/AuthLayout';

export function loginErrorText(e: unknown): string {
  if (e instanceof ApiError) {
    if (e.code === 'ACCOUNT_LOCKED') return e.message;
    if (e.status === 401) return 'Email or password is wrong.';
    if (e.status === 429) return 'Too many attempts. Please wait a few minutes and try again.';
  }
  return 'Could not log in. Please try again.';
}

export default function LoginPage() {
  const { user, login } = useAuth();
  const nav = useNavigate();
  const [params] = useSearchParams();
  const next = safeNext(params.get('next'));
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  if (user && !user.mustChangePassword) return <Navigate to={next ?? roleHome(user.role)} replace />;

  async function submit(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      const me = await login(email.trim(), password);
      nav(me.mustChangePassword ? '/change-password' : next ?? roleHome(me.role), { replace: true });
    } catch (err) {
      setError(loginErrorText(err));
      setPassword('');
    } finally { setBusy(false); }
  }

  return (
    <AuthLayout title="Log in">
      <form onSubmit={submit} noValidate>
        <Stack spacing={2}>
          {error && <Alert severity="error" role="alert">{error}</Alert>}
          <TextField label="Email" type="email" autoComplete="username" autoFocus required value={email} onChange={(e) => setEmail(e.target.value)} />
          <TextField label="Password" type="password" autoComplete="current-password" required value={password} onChange={(e) => setPassword(e.target.value)} />
          <Button type="submit" variant="contained" size="large" disabled={busy || !email || !password} sx={{ minHeight: 48 }}>Log in</Button>
          <Link component={RouterLink} to="/forgot-password" variant="body2">Forgot your password?</Link>
        </Stack>
      </form>
    </AuthLayout>
  );
}
