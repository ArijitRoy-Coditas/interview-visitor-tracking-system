import { useQuery } from '@tanstack/react-query';
import { Alert, Box, CircularProgress, Divider, Drawer, IconButton, Stack, Typography } from '@mui/material';
import CloseIcon from '@mui/icons-material/Close';
import { api } from '../../api';
import StatusChip from '../../components/StatusChip';
import type { InterviewCard } from '../../types';
import { clockTime } from './guardData';

interface TimelineEntry { at: string; time: string; action: string; actor: string; text: string }

function Item({ label, children }: { label: string; children: React.ReactNode }) {
  if (children === null || children === undefined || children === '') return null;
  return (
    <Box sx={{ display: 'flex', justifyContent: 'space-between', gap: 2, py: 0.5 }}>
      <Typography component="dt" color="text.secondary">{label}</Typography>
      <Typography component="dd" sx={{ m: 0, textAlign: 'right', fontWeight: 600 }}>{children}</Typography>
    </Box>
  );
}

/** Minimal detail view for the guard: no phone, no email (the guard card does not have them). */
export default function CardDrawer({ card, timeZone, onClose }: { card: InterviewCard | null; timeZone?: string; onClose: () => void }) {
  const open = card !== null;
  // the version is part of the key, so the timeline reloads whenever the interview changes
  const timeline = useQuery({
    queryKey: ['timeline', card?.id, card?.version],
    queryFn: () => api<TimelineEntry[]>('GET', `/api/interviews/${card!.id}/timeline`),
    enabled: open,
  });
  const t = (iso: string | null) => (iso ? clockTime(iso, timeZone) : null);
  return (
    <Drawer anchor="right" open={open} onClose={onClose} slotProps={{ paper: { sx: { width: { xs: '100%', sm: 400 }, p: 2 }, role: 'dialog', 'aria-modal': true, 'aria-labelledby': 'drawer-title' } as object }}>
      {card && (
        <>
          <Stack direction="row" alignItems="center" justifyContent="space-between" sx={{ mb: 1 }}>
            <Typography id="drawer-title" variant="h6" component="h2">{card.candidateName}</Typography>
            <IconButton aria-label="Close details" onClick={onClose} autoFocus sx={{ width: 48, height: 48 }}><CloseIcon /></IconButton>
          </Stack>
          <Stack direction="row" spacing={1} sx={{ mb: 1 }}><StatusChip status={card.status} /></Stack>
          <Box component="dl" sx={{ m: 0 }}>
            <Item label="Reference">{card.ref}</Item>
            <Item label="Position">{card.position}</Item>
            <Item label="Room">{card.roomName}</Item>
            <Item label="Interviewer">{card.interviewerName}</Item>
            <Item label="Checked in">{t(card.checkedInAt)}</Item>
            <Item label="Interview started">{t(card.startedAt)}</Item>
            <Item label="Allotted time">{`${card.allottedMinutes} min`}</Item>
            <Item label="Current deadline">{t(card.deadlineAt)}</Item>
            <Item label="Overtime since">{t(card.overtimeStartedAt)}</Item>
            <Item label="Terminated at">{t(card.terminatedAt)}</Item>
            <Item label="Extensions">{`${card.extensionsUsed} of ${card.maxExtensions} used`}</Item>
            {card.leftFlag && <Item label="Interviewer says">Candidate already left — please verify</Item>}
          </Box>
          <Divider sx={{ my: 2 }} />
          <Typography variant="subtitle1" component="h3" gutterBottom>Timeline</Typography>
          {timeline.isLoading && <CircularProgress size={24} aria-label="Loading timeline" />}
          {timeline.isError && <Alert severity="error" role="alert">Could not load the timeline.</Alert>}
          {timeline.data && timeline.data.length === 0 && <Typography color="text.secondary">No events yet.</Typography>}
          {timeline.data && timeline.data.length > 0 && (
            <Box component="ol" sx={{ m: 0, pl: 0, listStyle: 'none' }}>
              {timeline.data.map((e, i) => (
                <Box component="li" key={`${e.at}-${i}`} sx={{ py: 0.5 }}>
                  <Typography variant="body2"><strong>{e.time}</strong> — {e.text}</Typography>
                </Box>
              ))}
            </Box>
          )}
        </>
      )}
    </Drawer>
  );
}
