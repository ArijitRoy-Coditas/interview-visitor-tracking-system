import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Alert, Avatar, Box, Button, CircularProgress, Divider, Drawer, IconButton, Stack, Typography } from '@mui/material';
import CloseIcon from '@mui/icons-material/Close';
import { api } from '../../../api';
import ErrorNote from '../../../components/ErrorNote';
import StatusChip from '../../../components/StatusChip';
import { dateTime, initials } from '../../../format';
import FlagChips from './FlagChips';
import NoteDialog from './NoteDialog';
import type { AdminDetail } from './adminTypes';

interface TimelineEntry { at: string; time: string; action: string; actor: string; text: string }

const detailKey = (id: string | null) => ['live', 'admin', 'detail', id] as const;
const label = (s?: string | null) => (s ? s.toLowerCase().replace(/_/g, ' ') : '');

function Item({ label: l, children }: { label: string; children: React.ReactNode }) {
  if (children === null || children === undefined || children === '' || children === false) return null;
  return (
    <Box sx={{ display: 'flex', justifyContent: 'space-between', gap: 2, py: 0.5 }}>
      <Typography component="dt" color="text.secondary">{l}</Typography>
      <Typography component="dd" sx={{ m: 0, textAlign: 'right', fontWeight: 600, wordBreak: 'break-word' }}>{children}</Typography>
    </Box>
  );
}

function Section({ title, children }: { title: string; children: React.ReactNode }) {
  return (
    <Box component="section" aria-label={title} sx={{ mt: 2 }}>
      <Typography variant="subtitle1" component="h3" sx={{ fontWeight: 700 }} gutterBottom>{title}</Typography>
      {children}
    </Box>
  );
}

type Dialog = 'ack' | 'force' | null;

/** Everything about one interview for the Admin: contact data (ID number only as its last 4 digits), histories, timeline, and the two Admin actions. */
export default function InterviewDrawer({ id, timeZone, onClose }: { id: string | null; timeZone?: string; onClose: () => void }) {
  const qc = useQueryClient();
  const open = id !== null;
  const detail = useQuery({ queryKey: detailKey(id), queryFn: () => api<AdminDetail>('GET', `/api/admin/interviews/${id}`), enabled: open });
  const card = detail.data?.card;
  // not under 'live': the timeline is an array without ids and must not be "patched" like a list of cards. The version re-keys it.
  const timeline = useQuery({
    queryKey: ['admin', 'timeline', id, card?.version],
    queryFn: () => api<TimelineEntry[]>('GET', `/api/interviews/${id}/timeline`),
    enabled: open && !!card,
  });
  const [dialog, setDialog] = useState<Dialog>(null);

  const done = () => {
    setDialog(null);
    void qc.invalidateQueries({ queryKey: ['live', 'admin'] });
    void qc.invalidateQueries({ queryKey: ['admin'] });
  };
  // Not optimistic: the dialog stays open with a spinner until the server answers (FR-DB-7).
  const ack = useMutation({ mutationFn: (note: string) => api('POST', `/api/admin/alerts/${card!.alert!.id}/acknowledge`, { note }), onSuccess: done });
  const force = useMutation({ mutationFn: (note: string) => api('POST', `/api/admin/interviews/${id}/force-exit`, { note }), onSuccess: done });
  const closeDialog = () => { setDialog(null); ack.reset(); force.reset(); };

  const t = (iso?: string | null) => dateTime(iso, timeZone, { seconds: true, year: true });
  const d = detail.data;

  return (
    <Drawer anchor="right" open={open} onClose={onClose} slotProps={{ paper: { sx: { width: { xs: '100%', sm: 480 }, p: 2 }, role: 'dialog', 'aria-modal': true, 'aria-labelledby': 'admin-drawer-title' } as object }}>
      <Stack direction="row" alignItems="center" justifyContent="space-between" sx={{ mb: 1 }}>
        <Typography id="admin-drawer-title" variant="h6" component="h2">{card ? card.candidateName : 'Interview details'}</Typography>
        <IconButton aria-label="Close details" onClick={onClose} autoFocus sx={{ width: 48, height: 48 }}><CloseIcon /></IconButton>
      </Stack>
      {detail.isLoading && <Box role="status"><CircularProgress size={28} aria-label="Loading details" /></Box>}
      {detail.isError && <ErrorNote error={detail.error} onRetry={() => void detail.refetch()} />}
      {d && card && (
        <>
          <Stack direction="row" spacing={2} alignItems="center" sx={{ mb: 1 }}>
            <Avatar variant="rounded" src={card.photoUrl ?? undefined} alt={`Photo of ${card.candidateName}`} sx={{ width: 96, height: 96, fontSize: 32 }}>{initials(card.candidateName)}</Avatar>
            <Box>
              <StatusChip status={card.status} />
              <FlagChips card={card} />
              <Typography variant="body2" color="text.secondary" sx={{ mt: 0.5 }}>{card.ref}</Typography>
            </Box>
          </Stack>

          {(card.alert?.status === 'OPEN' || card.status !== 'EXITED') && (
            <Stack direction="row" spacing={1} useFlexGap flexWrap="wrap" sx={{ my: 1 }}>
              {card.alert?.status === 'OPEN' && <Button variant="outlined" onClick={() => setDialog('ack')} sx={{ minHeight: 48 }}>Acknowledge on behalf</Button>}
              {card.status !== 'EXITED' && <Button variant="outlined" color="error" onClick={() => setDialog('force')} sx={{ minHeight: 48 }}>Force exit</Button>}
            </Stack>
          )}

          <Section title="Candidate">
            <Box component="dl" sx={{ m: 0 }}>
              <Item label="Phone">{d.candidate.phone}</Item>
              <Item label="Email">{d.candidate.email}</Item>
              <Item label="ID proof">{d.candidate.idProofType ? `${label(d.candidate.idProofType)}${d.candidate.idProofLast4 ? ` ending ${d.candidate.idProofLast4}` : ''}` : ''}</Item>
              {d.candidate.purged && <Item label="Personal data">Removed (retention)</Item>}
            </Box>
          </Section>

          <Section title="Interview">
            <Box component="dl" sx={{ m: 0 }}>
              <Item label="Position">{card.position}</Item>
              <Item label="Room">{card.roomName}</Item>
              <Item label="Interviewer">{card.interviewerName}</Item>
              <Item label="Checked in by">{d.checkedInBy}</Item>
              <Item label="Checked in">{t(card.checkedInAt)}</Item>
              <Item label="Started">{t(card.startedAt)}</Item>
              <Item label="Allotted time">{`${card.allottedMinutes} min`}</Item>
              <Item label="Deadline">{t(card.deadlineAt)}</Item>
              <Item label="Overtime since">{t(card.overtimeStartedAt)}</Item>
              <Item label="Terminated">{t(card.terminatedAt)}</Item>
              <Item label="Exited">{t(card.exitedAt)}</Item>
              <Item label="Exit type">{label(card.exitType)}</Item>
              <Item label="Exited by">{d.exitedBy}</Item>
              <Item label="Exit time back-dated">{card.exitTimeBackdated ? 'Yes' : ''}</Item>
              <Item label="Exit note">{d.exitNote}</Item>
              <Item label="Extensions">{`${card.extensionsUsed} of ${card.maxExtensions} used`}</Item>
            </Box>
          </Section>

          <Section title="Extensions">
            {d.extensions.length === 0 ? <Typography color="text.secondary">None.</Typography> : (
              <Box component="ol" sx={{ m: 0, pl: 0, listStyle: 'none' }}>
                {d.extensions.map((x) => (
                  <Box component="li" key={x.extensionNo} sx={{ py: 0.5 }}>
                    <Typography variant="body2"><strong>#{x.extensionNo}</strong> +{x.minutes} min by {x.extendedBy} at {t(x.extendedAt)}</Typography>
                  </Box>
                ))}
              </Box>
            )}
          </Section>

          <Section title="Alerts">
            {d.alerts.length === 0 ? <Typography color="text.secondary">No overtime alert.</Typography> : (
              <Box component="ol" sx={{ m: 0, pl: 0, listStyle: 'none' }}>
                {d.alerts.map((a) => (
                  <Box component="li" key={a.id} sx={{ py: 0.5 }}>
                    <Typography variant="body2">
                      <strong>Cycle {a.cycleNo}</strong>: {label(a.status)}, opened {t(a.openedAt)}, {a.remindersSent} of {a.maxReminders} reminders
                      {a.escalatedAt ? `, escalated ${t(a.escalatedAt)}` : ''}{a.exhaustedAt ? `, nobody answered (${t(a.exhaustedAt)})` : ''}
                      {a.acknowledgedAt ? `, acknowledged by ${a.acknowledgedBy ?? 'someone'} (${label(a.ackMethod)}) ${t(a.acknowledgedAt)}` : ''}
                      {a.closeReason ? `, closed: ${label(a.closeReason)}` : ''}
                    </Typography>
                  </Box>
                ))}
              </Box>
            )}
          </Section>

          <Section title="Emails">
            {d.emails.length === 0 ? <Typography color="text.secondary">No emails.</Typography> : (
              <Box component="ul" sx={{ m: 0, pl: 0, listStyle: 'none' }}>
                {d.emails.map((e) => (
                  <Box component="li" key={e.id} sx={{ py: 0.5 }}>
                    <Typography variant="body2"><strong>{e.status}</strong> {label(e.type)} to {e.to ?? 'nobody'} ({e.attempts} attempt{e.attempts === 1 ? '' : 's'}), {t(e.sentAt ?? e.createdAt)}</Typography>
                  </Box>
                ))}
              </Box>
            )}
          </Section>

          <Divider sx={{ my: 2 }} />
          <Typography variant="subtitle1" component="h3" sx={{ fontWeight: 700 }} gutterBottom>Timeline</Typography>
          {timeline.isLoading && <CircularProgress size={24} aria-label="Loading timeline" />}
          {timeline.isError && <Alert severity="error" role="alert">Could not load the timeline.</Alert>}
          {timeline.data && timeline.data.length === 0 && <Typography color="text.secondary">No events yet.</Typography>}
          {timeline.data && timeline.data.length > 0 && (
            <Box component="ol" aria-label="Timeline" sx={{ m: 0, pl: 0, listStyle: 'none' }}>
              {timeline.data.map((e, i) => <Box component="li" key={`${e.at}-${i}`} sx={{ py: 0.5 }}><Typography variant="body2"><strong>{e.time}</strong> — {e.text}</Typography></Box>)}
            </Box>
          )}

          <NoteDialog open={dialog === 'ack'} title="Acknowledge on the interviewer's behalf?" noteLabel="Why are you acknowledging for them?" confirmLabel="Acknowledge"
            busy={ack.isPending} error={ack.error} onConfirm={(n) => ack.mutate(n)} onClose={closeDialog}>
            This tells the system that {card.interviewerName} knows {card.candidateName} is over time, so the guard may extend. It is recorded in the audit log with your reason.
          </NoteDialog>
          <NoteDialog open={dialog === 'force'} title="Close this interview?" noteLabel="Why is it being closed?" confirmLabel="Force exit" danger
            busy={force.isPending} error={force.error} onConfirm={(n) => force.mutate(n)} onClose={closeDialog}>
            {card.candidateName} will be marked as exited and all open alerts are closed. Use it for stale interviews the guard did not close. It is recorded in the audit log with your reason.
          </NoteDialog>
        </>
      )}
    </Drawer>
  );
}
