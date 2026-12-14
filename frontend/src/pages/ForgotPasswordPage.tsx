import { useState, type FormEvent } from 'react';
import { Link as RouterLink } from 'react-router-dom';
import { Alert, Button, Link, Stack, TextField, Typography } from '@mui/material';
import { api, ApiError } from '../api';
import AuthLayout from '../components/AuthLayout';

export default function ForgotPasswordPage() {
  const [email, setEmail] = useState('');
  const [sent, setSent] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  async function submit(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      await api('POST', '/api/auth/forgot-password', { email: email.trim() });
      setSent(true);
    } catch (err) {
      setError(err instanceof ApiError && err.status === 429 ? 'Too many requests. Please wait a few minutes.' : 'Something went wrong. Please try again.');
    } finally { setBusy(false); }
  }

  return (
    <AuthLayout title="Forgot your password?">
      {sent ? (
        <Stack spacing={2}>
          <Alert severity="success">If that email exists, we sent a link. It works once and expires in 1 hour.</Alert>
          <Link component={RouterLink} to="/login">Back to log in</Link>
        </Stack>
      ) : (
        <form onSubmit={submit} noValidate>
          <Stack spacing={2}>
            <Typography variant="body2">Enter your email and we will send you a link to choose a new password.</Typography>
            {error && <Alert severity="error" role="alert">{error}</Alert>}
            <TextField label="Email" type="email" autoComplete="username" autoFocus required value={email} onChange={(e) => setEmail(e.target.value)} />
            <Button type="submit" variant="contained" size="large" disabled={busy || !email} sx={{ minHeight: 48 }}>Send link</Button>
            <Link component={RouterLink} to="/login" variant="body2">Back to log in</Link>
          </Stack>
        </form>
      )}
    </AuthLayout>
  );
}
