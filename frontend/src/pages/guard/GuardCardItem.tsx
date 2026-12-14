import { useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import {
  Alert, Avatar, Box, Button, ButtonBase, CircularProgress, Dialog, DialogActions, DialogContent, DialogContentText, DialogTitle,
  Paper, Stack, Typography,
} from '@mui/material';
import MoreTimeIcon from '@mui/icons-material/MoreTime';
import ExitToAppIcon from '@mui/icons-material/ExitToApp';
import { api, ApiError } from '../../api';
import AlertStatus from '../../components/AlertStatus';
import Countdown from '../../components/Countdown';
import StatusChip from '../../components/StatusChip';
import { patchCardList } from '../../live/liveCache';
import type { InterviewCard } from '../../types';
import type { PublicSettings } from './guardData';

const BORDER: Record<InterviewCard['status'], string> = {
  CHECKED_IN: '#0277bd', IN_INTERVIEW: '#2e7d32', OVERTIME: '#ed6c02', EXTENDED: '#ed6c02', TERMINATED: '#b71c1c', EXITED: '#757575',
};

const initials = (name: string) => name.split(/\s+/).filter(Boolean).slice(0, 2).map((p) => p[0]?.toUpperCase()).join('');

export function extendLabel(card: Pick<InterviewCard, 'extensionsUsed' | 'maxExtensions'>, extensionMinutes: number | undefined): string {
  return extensionMinutes === undefined ? 'Extend' : `Extend +${extensionMinutes} min (${card.extensionsUsed} of ${card.maxExtensions} used)`;
}

/** The server answer is the truth: write it into every snapshot (the SSE event then confirms; older versions are ignored). */
function useWriteCard() {
  const qc = useQueryClient();
  return (card: InterviewCard) => {
    qc.setQueriesData({ queryKey: ['live'] }, (old: unknown) => (Array.isArray(old) ? patchCardList(old as InterviewCard[], card).list : old));
  };
}

export default function GuardCardItem({ card, settings, onOpen }: { card: InterviewCard; settings?: PublicSettings; onOpen: () => void }) {
  const qc = useQueryClient();
  const writeCard = useWriteCard();
  const [confirmExit, setConfirmExit] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const onFail = (e: Error) => {
    setConfirmExit(false);
    setError(e instanceof ApiError ? e.message : 'Could not reach the server. Please try again.');
    void qc.invalidateQueries({ queryKey: ['live'] }); // 409 (stale screen / not allowed any more): show what the server says now
  };
  const extend = useMutation<InterviewCard, Error>({
    mutationFn: () => api<InterviewCard>('POST', `/api/interviews/${card.id}/extend`, { expectedExtensionsUsed: card.extensionsUsed }),
    onMutate: () => setError(null),
    onSuccess: writeCard,
    onError: onFail,
  });
  const exit = useMutation<InterviewCard, Error>({
    mutationFn: () => api<InterviewCard>('POST', `/api/interviews/${card.id}/exit`),
    onMutate: () => setError(null),
    onSuccess: (c) => { setConfirmExit(false); writeCard(c); },
    onError: onFail,
  });
  const busy = extend.isPending || exit.isPending;
  const reasonId = `extend-reason-${card.id}`;
  const showReason = !card.canExtend && !!card.extendBlockedReason;

  return (
    <Paper component="article" aria-label={`${card.candidateName}, ${card.roomName}`} variant="outlined"
      sx={{ p: 2, borderLeft: `8px solid ${BORDER[card.status]}`, display: 'flex', flexDirection: 'column', gap: 1.5 }}>
      <ButtonBase onClick={onOpen} aria-haspopup="dialog" sx={{ display: 'flex', justifyContent: 'flex-start', textAlign: 'left', gap: 2, borderRadius: 1, width: '100%', minHeight: 48 }}>
        <Avatar variant="rounded" src={card.photoUrl ?? undefined} alt={`Photo of ${card.candidateName}`} sx={{ width: 72, height: 72, fontSize: 24 }}>{initials(card.candidateName)}</Avatar>
        <Box sx={{ minWidth: 0 }}>
          <Typography variant="h6" component="h2" sx={{ lineHeight: 1.2 }}>{card.candidateName}</Typography>
          <Typography variant="body2" color="text.secondary">{card.position}</Typography>
          <Typography variant="body2">{card.roomName} · Interviewer: {card.interviewerName}</Typography>
          <Box component="span" sx={{ position: 'absolute', width: '1px', height: '1px', overflow: 'hidden', clip: 'rect(0 0 0 0)', whiteSpace: 'nowrap' }}>Open details</Box>
        </Box>
      </ButtonBase>

      <Stack direction="row" spacing={1.5} alignItems="center" flexWrap="wrap" useFlexGap>
        <StatusChip status={card.status} />
        <Typography component="span" fontWeight={700} fontSize={18}><Countdown deadlineAt={card.deadlineAt} /></Typography>
        {card.extensionsUsed > 0 && <Typography component="span" variant="body2">Extended {card.extensionsUsed}/{card.maxExtensions}</Typography>}
      </Stack>

      {card.leftFlag && <Alert severity="info">Interviewer says the candidate already left — please verify and mark exit.</Alert>}
      <AlertStatus card={card} />
      {error && <Alert severity="error" role="alert" onClose={() => setError(null)}>{error}</Alert>}

      <Stack direction={{ xs: 'column', sm: 'row' }} spacing={1} sx={{ mt: 'auto' }}>
        <Button variant="contained" disabled={!card.canExtend || busy} aria-describedby={showReason ? reasonId : undefined}
          onClick={() => extend.mutate()} sx={{ minHeight: 48, flex: 1 }}
          startIcon={extend.isPending ? <CircularProgress size={18} color="inherit" aria-hidden /> : <MoreTimeIcon />}>
          {extendLabel(card, settings?.extensionMinutes)}
        </Button>
        <Button variant="outlined" color="inherit" disabled={busy} onClick={() => setConfirmExit(true)} sx={{ minHeight: 48, flex: 1 }}
          startIcon={exit.isPending ? <CircularProgress size={18} color="inherit" aria-hidden /> : <ExitToAppIcon />}>
          Mark Exit
        </Button>
      </Stack>
      {showReason && <Typography id={reasonId} variant="body2" color="text.secondary">{card.extendBlockedReason}</Typography>}

      <Dialog open={confirmExit} onClose={() => !exit.isPending && setConfirmExit(false)} aria-labelledby={`exit-title-${card.id}`}>
        <DialogTitle id={`exit-title-${card.id}`}>Mark {card.candidateName} as exited?</DialogTitle>
        <DialogContent><DialogContentText>{card.candidateName} will be removed from the list of people inside.</DialogContentText></DialogContent>
        <DialogActions>
          <Button onClick={() => setConfirmExit(false)} disabled={exit.isPending} autoFocus sx={{ minHeight: 48 }}>Cancel</Button>
          <Button variant="contained" color="error" onClick={() => exit.mutate()} disabled={exit.isPending} sx={{ minHeight: 48 }}
            startIcon={exit.isPending ? <CircularProgress size={18} color="inherit" aria-hidden /> : undefined}>Mark exited</Button>
        </DialogActions>
      </Dialog>
    </Paper>
  );
}
