import { useMemo, useState, type SyntheticEvent } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Alert, Box, Button, CircularProgress, Dialog, DialogActions, DialogContent, DialogContentText, DialogTitle, Tab, Tabs, Typography } from '@mui/material';
import DoneAllIcon from '@mui/icons-material/DoneAll';
import Grid from '@mui/material/Grid2';
import { api } from '../../api';
import { patchCardList } from '../../live/liveCache';
import type { InterviewCard } from '../../types';
import CandidateCard, { type CardAction } from './CandidateCard';
import InterviewerHistory from './InterviewerHistory';
import PendingAckCard from './PendingAckCard';

/** Starts with 'live': useLiveEvents patches arrays of cards under such keys. The queryFn MUST return the array. */
export const ACTIVE_KEY = ['live', 'interviewer', 'active'] as const;

type Notice = { severity: 'success' | 'warning' | 'error'; text: string };

export default function InterviewerDashboardPage() {
  const qc = useQueryClient();
  const [tab, setTab] = useState<'today' | 'history'>('today');
  const [busy, setBusy] = useState<Record<string, CardAction>>({});
  const [ackAll, setAckAll] = useState(false);
  const [notice, setNotice] = useState<Notice | null>(null);
  const [leftTarget, setLeftTarget] = useState<InterviewCard | null>(null);

  const active = useQuery({
    queryKey: ACTIVE_KEY,
    queryFn: async () => (await api<{ items: InterviewCard[] }>('GET', '/api/interviewer/interviews?scope=active')).items,
  });

  // A live event can deliver EXITED before the snapshot reloads: never show those here.
  const cards = useMemo(() => (active.data ?? []).filter((c) => c.status !== 'EXITED'), [active.data]);
  const pending = cards.filter((c) => c.alert?.status === 'OPEN' && c.status !== 'TERMINATED');
  const pendingIds = new Set(pending.map((c) => c.id));
  const others = cards.filter((c) => !pendingIds.has(c.id));
  const anyBusy = Object.keys(busy).length > 0 || ackAll;

  const refresh = () => qc.invalidateQueries({ queryKey: ACTIVE_KEY });

  /** Not optimistic: wait for the server. Returns an error message, or null on success. */
  async function run(card: InterviewCard, action: CardAction): Promise<string | null> {
    setBusy((b) => ({ ...b, [card.id]: action }));
    try {
      if (action === 'ack') {
        await api('POST', `/api/interviews/${card.id}/acknowledge`); // answers {result}, not a card: reload the snapshot
        await refresh();
      } else {
        const updated = await api<InterviewCard>('POST', `/api/interviews/${card.id}/${action === 'start' ? 'start' : 'left-flag'}`);
        let unknown = false;
        qc.setQueryData<InterviewCard[]>(ACTIVE_KEY, (old) => {
          if (!old) return old;
          const r = patchCardList(old, updated);
          unknown = r.unknown;
          return r.list;
        });
        if (unknown) await refresh();
      }
      return null;
    } catch (e) {
      void refresh(); // the card may have changed under us (409): show the truth
      return e instanceof Error ? e.message : 'Something went wrong.';
    } finally {
      setBusy((b) => { const n = { ...b }; delete n[card.id]; return n; });
    }
  }

  async function single(card: InterviewCard, action: CardAction) {
    setNotice(null);
    const err = await run(card, action);
    if (err) setNotice({ severity: 'error', text: `${card.candidateName}: ${err}` });
  }

  async function acknowledgeAll() {
    setNotice(null);
    setAckAll(true);
    const targets = [...pending];
    const failures: string[] = [];
    for (const c of targets) {
      const err = await run(c, 'ack');
      if (err) failures.push(`${c.candidateName} (${err})`);
    }
    setAckAll(false);
    const ok = targets.length - failures.length;
    setNotice(failures.length === 0
      ? { severity: 'success', text: `Acknowledged ${ok} candidate${ok === 1 ? '' : 's'}.` }
      : { severity: 'warning', text: `Acknowledged ${ok} of ${targets.length}. Could not acknowledge: ${failures.join('; ')}.` });
  }

  function confirmLeft() {
    const card = leftTarget;
    setLeftTarget(null);
    if (card) void single(card, 'left');
  }

  return (
    <Box>
      <Typography variant="h4" component="h1" gutterBottom>My candidates</Typography>

      {notice && <Alert severity={notice.severity} role={notice.severity === 'success' ? 'status' : 'alert'} onClose={() => setNotice(null)} sx={{ mb: 2 }}>{notice.text}</Alert>}

      {active.isError && (
        <Alert severity="error" sx={{ mb: 2 }} action={<Button color="inherit" onClick={() => void active.refetch()}>Retry</Button>}>
          Could not load your candidates. {(active.error as Error).message}
        </Alert>
      )}

      {/* Always mounted so screen readers announce a new pending acknowledgement when it appears. */}
      <Box aria-live="polite" aria-atomic="true">
        {pending.length > 0 && (
          <Typography variant="h5" component="h2" sx={{ color: 'error.dark', fontWeight: 700 }}>
            {pending.length === 1 ? '1 candidate is waiting for your acknowledgement' : `${pending.length} candidates are waiting for your acknowledgement`}
          </Typography>
        )}
      </Box>
      {pending.length > 0 && (
        <Box component="section" aria-label="Pending acknowledgements" sx={{ mb: 4, mt: 1 }}>
          {pending.length > 1 && (
            <Button variant="contained" color="error" size="large" startIcon={ackAll ? <CircularProgress size={22} color="inherit" aria-hidden /> : <DoneAllIcon />}
              disabled={anyBusy} onClick={() => void acknowledgeAll()} sx={{ minHeight: 56, mb: 2, fontWeight: 700 }}>
              Acknowledge all ({pending.length})
            </Button>
          )}
          <Grid container spacing={2}>
            {pending.map((c) => (
              <Grid key={c.id} size={{ xs: 12, md: 6, lg: 4 }}>
                <PendingAckCard card={c} busy={busy[c.id] === 'ack'} disabled={anyBusy} onAcknowledge={(x) => void single(x, 'ack')} onLeft={setLeftTarget} />
              </Grid>
            ))}
          </Grid>
        </Box>
      )}

      <Tabs value={tab} onChange={(_: SyntheticEvent, v: 'today' | 'history') => setTab(v)} aria-label="My candidates views" sx={{ mb: 2 }}>
        <Tab value="today" label="Today" id="tab-today" aria-controls="panel-today" sx={{ minHeight: 48 }} />
        <Tab value="history" label="History" id="tab-history" aria-controls="panel-history" sx={{ minHeight: 48 }} />
      </Tabs>

      <Box role="tabpanel" id="panel-today" aria-labelledby="tab-today" hidden={tab !== 'today'}>
        {tab === 'today' && (
          <>
            {active.isLoading && <Box role="status" sx={{ display: 'flex', gap: 1, alignItems: 'center' }}><CircularProgress size={24} /> Loading your candidates…</Box>}
            {active.isSuccess && cards.length === 0 && <Typography>No candidates assigned to you right now</Typography>}
            {active.isSuccess && cards.length > 0 && others.length === 0 && <Typography>No other candidates right now.</Typography>}
            <Grid container spacing={2}>
              {others.map((c) => (
                <Grid key={c.id} size={{ xs: 12, md: 6, lg: 4 }}>
                  <CandidateCard card={c} busy={busy[c.id]} disabled={anyBusy} onStart={(x) => void single(x, 'start')} onLeft={setLeftTarget} />
                </Grid>
              ))}
            </Grid>
          </>
        )}
      </Box>
      <Box role="tabpanel" id="panel-history" aria-labelledby="tab-history" hidden={tab !== 'history'}>
        {tab === 'history' && <InterviewerHistory />}
      </Box>

      <Dialog open={!!leftTarget} onClose={() => setLeftTarget(null)} aria-labelledby="left-title" aria-describedby="left-desc">
        <DialogTitle id="left-title">Tell the guard this candidate has already left?</DialogTitle>
        <DialogContent>
          <DialogContentText id="left-desc">
            {leftTarget?.candidateName}{leftTarget ? ` (${leftTarget.roomName})` : ''}. The guard will see your report. The candidate is only marked as exited when the guard confirms it.
          </DialogContentText>
        </DialogContent>
        <DialogActions sx={{ p: 2, gap: 1 }}>
          <Button sx={{ minHeight: 48 }} onClick={() => setLeftTarget(null)}>Cancel</Button>
          <Button sx={{ minHeight: 48 }} variant="contained" onClick={confirmLeft}>Yes, tell the guard</Button>
        </DialogActions>
      </Dialog>
    </Box>
  );
}
