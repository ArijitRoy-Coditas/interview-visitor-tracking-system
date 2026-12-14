import { useEffect, useState } from 'react';
import { useParams } from 'react-router-dom';
import { Alert, Box, Button, CircularProgress, Container, Paper, Stack, Typography } from '@mui/material';
import { api, ApiError } from '../api';
import { overBy } from '../format';
import type { AckPreview, AckResult } from '../types';

/**
 * Public page behind the emailed link. Opening it only SHOWS the alert (GET): mail scanners pre-fetch links.
 * The interviewer acknowledges with one explicit tap (POST).
 */
export default function AckPage() {
  const { token = '' } = useParams();
  const [preview, setPreview] = useState<AckPreview | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [done, setDone] = useState<AckResult | null>(null);

  useEffect(() => {
    api<AckPreview>('GET', `/api/public/acks/${encodeURIComponent(token)}`)
      .then(setPreview)
      .catch((e: ApiError) => setError(e.status === 404 ? 'This link is not valid.' : 'Something went wrong. Please try again.'));
  }, [token]);

  async function acknowledge(all: boolean) {
    setBusy(true);
    try { setDone(await api<AckResult>('POST', `/api/public/acks/${encodeURIComponent(token)}`, all ? { all: true } : {})); }
    catch { setError('Could not acknowledge. Please try again.'); }
    finally { setBusy(false); }
  }

  return (
    <Container maxWidth="sm" sx={{ py: 4 }}>
      <Paper sx={{ p: 3 }}>
        <Typography variant="h5" component="h1" gutterBottom>Interview over time</Typography>
        {error && <Alert severity="error">{error}</Alert>}
        {!error && !preview && <Box textAlign="center" py={3}><CircularProgress aria-label="Loading" /></Box>}
        {!error && preview && <Body preview={preview} done={done} busy={busy} onAck={acknowledge} />}
      </Paper>
    </Container>
  );
}

function Body({ preview, done, busy, onAck }: { preview: AckPreview; done: AckResult | null; busy: boolean; onAck: (all: boolean) => void }) {
  const state = done ? done.result : preview.state;
  if (state === 'ACKNOWLEDGED' || state === 'ALREADY_ACKNOWLEDGED') {
    const more = done?.alsoAcknowledged ?? 0;
    return <Alert severity="success">Acknowledged. The guard can now extend.{more > 0 ? ` ${more} more alert(s) acknowledged too.` : ''}</Alert>;
  }
  if (state === 'OUTDATED') return <Alert severity="info">This alert is outdated. Open your dashboard for the current one.</Alert>;
  if (state === 'EXITED') return <Alert severity="info">The candidate has already left. No action needed.</Alert>;
  if (state === 'TERMINATED') return <Alert severity="warning">Time is over. The candidate must leave now.</Alert>;
  if (state === 'EXPIRED') return <Alert severity="info">This link has expired.</Alert>;
  if (state === 'LOGIN_REQUIRED')
    return <Alert severity="info" action={<Button color="inherit" href={`/login?next=${encodeURIComponent(location.pathname)}`}>Log in</Button>}>Please log in to acknowledge.</Alert>;
  return (
    <Stack spacing={2}>
      <Typography><strong>{preview.candidateName}</strong> — {preview.room} ({preview.ref})</Typography>
      <Typography>Over time by <strong>{overBy(preview.overBySeconds)}</strong>. Tap the button so the security desk knows you have seen this.</Typography>
      <Button variant="contained" size="large" disabled={busy} onClick={() => onAck(false)} sx={{ minHeight: 56 }}>Acknowledge</Button>
      {preview.others.length > 0 && (
        <>
          <Typography variant="subtitle2">You have {preview.others.length} other pending alert(s):</Typography>
          <ul>{preview.others.map((o) => <li key={o.ref}>{o.candidateName} — {o.room}, over by {overBy(o.overBySeconds)}</li>)}</ul>
          <Button variant="outlined" size="large" disabled={busy} onClick={() => onAck(true)} sx={{ minHeight: 56 }}>Acknowledge all ({preview.others.length + 1})</Button>
        </>
      )}
    </Stack>
  );
}
