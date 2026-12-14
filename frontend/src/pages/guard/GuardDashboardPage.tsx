import { useEffect, useMemo, useRef, useState } from 'react';
import { Link as RouterLink } from 'react-router-dom';
import { useQuery } from '@tanstack/react-query';
import { Alert, Box, Button, CircularProgress, Paper, Stack, Typography } from '@mui/material';
import AddIcon from '@mui/icons-material/Add';
import VolumeOffIcon from '@mui/icons-material/VolumeOff';
import VolumeUpIcon from '@mui/icons-material/VolumeUp';
import { api } from '../../api';
import { useLiveListener } from '../../live/LiveContext';
import type { InterviewCard } from '../../types';
import { createAlarm } from './alarm';
import CardDrawer from './CardDrawer';
import GuardCardItem from './GuardCardItem';
import { guardCounters, SNAPSHOT_KEY, visibleGuardCards } from './guardCards';
import { usePublicSettings } from './guardData';
import TerminatedBanner from './TerminatedBanner';

function Counter({ label, value, tone }: { label: string; value: number; tone?: 'warning' | 'error' }) {
  const colour = value > 0 && tone ? (tone === 'error' ? 'error.main' : 'warning.dark') : 'text.primary';
  return (
    <Box sx={{ textAlign: 'center', minWidth: 72 }}>
      <Typography variant="h5" component="div" sx={{ fontWeight: 700, color: colour, lineHeight: 1.1 }}>{value}</Typography>
      <Typography variant="body2" color="text.secondary">{label}</Typography>
    </Box>
  );
}

export default function GuardDashboardPage() {
  const settings = usePublicSettings();
  // 'live' root: the live-events hook (mounted in AppShell) patches arrays of cards in this query by itself
  const snapshot = useQuery({
    queryKey: SNAPSHOT_KEY,
    queryFn: () => api<InterviewCard[]>('GET', '/api/guard/interviews'),
    select: visibleGuardCards, // hide EXITED, re-sort by urgency (live patches change statuses/deadlines)
  });
  const cards = snapshot.data;
  const terminated = useMemo(() => (cards ?? []).filter((c) => c.status === 'TERMINATED'), [cards]);
  const counters = guardCounters(cards ?? []);
  const [openId, setOpenId] = useState<string | null>(null);
  const openCard = cards?.find((c) => c.id === openId) ?? null;

  // terminated alarm: sound only after the guard enabled it (autoplay rules), vibration where available
  const alarm = useMemo(() => createAlarm(), []);
  const [soundOn, setSoundOn] = useState(false);
  const [soundError, setSoundError] = useState(false);
  const alerted = useRef(new Set<string>()); // one alarm per terminated interview, whichever signal arrives first
  const ringFor = (id: string) => { if (!alerted.current.has(id)) { alerted.current.add(id); alarm.ring(); } };
  useLiveListener((e) => { if (e.type === 'interview.terminated' && typeof e.data?.id === 'string') ringFor(e.data.id); });
  useEffect(() => { terminated.forEach((c) => ringFor(c.id)); }, [terminated]); // eslint-disable-line react-hooks/exhaustive-deps

  async function toggleSound() {
    if (soundOn) { alarm.disable(); setSoundOn(false); return; }
    const ok = await alarm.enable(); // needs this tap: browsers block audio until a user gesture
    setSoundOn(ok);
    setSoundError(!ok);
  }

  return (
    <Box>
      <Stack direction={{ xs: 'column', sm: 'row' }} spacing={2} alignItems={{ sm: 'center' }} justifyContent="space-between" sx={{ mb: 2 }}>
        <Stack direction="row" spacing={2} alignItems="center" flexWrap="wrap" useFlexGap>
          <Typography variant="h5" component="h1">Inside now</Typography>
          <Button component={RouterLink} to="/guard/check-in" variant="contained" startIcon={<AddIcon />} sx={{ minHeight: 48 }}>New check-in</Button>
          <Button variant="outlined" aria-pressed={soundOn} onClick={toggleSound} startIcon={soundOn ? <VolumeUpIcon /> : <VolumeOffIcon />} sx={{ minHeight: 48 }}>
            {soundOn ? 'Sound on (tap to mute)' : 'Enable sound'}
          </Button>
        </Stack>
        <Stack direction="row" spacing={3} role="group" aria-label="Live counters">
          <Counter label="Inside" value={counters.inside} />
          <Counter label="Overtime" value={counters.overtime} tone="warning" />
          <Counter label="Terminated" value={counters.terminated} tone="error" />
        </Stack>
      </Stack>
      {soundError && <Alert severity="warning" sx={{ mb: 2 }} onClose={() => setSoundError(false)}>Sound is not available in this browser. The red banner and vibration still work.</Alert>}

      <TerminatedBanner cards={terminated} />

      {snapshot.isLoading && <Box textAlign="center" py={6}><CircularProgress aria-label="Loading candidates" /></Box>}
      {snapshot.isError && !cards && (
        <Alert severity="error" role="alert" action={<Button color="inherit" onClick={() => void snapshot.refetch()}>Retry</Button>}>
          Could not load the candidates inside. {snapshot.error instanceof Error ? snapshot.error.message : ''}
        </Alert>
      )}
      {cards && cards.length === 0 && (
        <Paper variant="outlined" sx={{ p: 4, textAlign: 'center' }}><Typography variant="h6" component="p">Nobody is inside right now</Typography></Paper>
      )}
      {cards && cards.length > 0 && (
        <Box component="ul" aria-label="Candidates inside" sx={{ listStyle: 'none', m: 0, p: 0, display: 'grid', gap: 2, gridTemplateColumns: { xs: '1fr', sm: 'repeat(2, 1fr)', lg: 'repeat(3, 1fr)' } }}>
          {cards.map((c) => (
            <Box component="li" key={c.id} sx={{ display: 'flex', '& > *': { flex: 1 } }}>
              <GuardCardItem card={c} settings={settings.data} onOpen={() => setOpenId(c.id)} />
            </Box>
          ))}
        </Box>
      )}

      <CardDrawer card={openCard} timeZone={settings.data?.companyTimezone} onClose={() => setOpenId(null)} />
    </Box>
  );
}
