import { Box, Button, Card, CardContent, CircularProgress, LinearProgress, Stack, Typography } from '@mui/material';
import CheckIcon from '@mui/icons-material/Check';
import NotificationsActiveIcon from '@mui/icons-material/NotificationsActive';
import SupportAgentIcon from '@mui/icons-material/SupportAgent';
import MeetingRoomIcon from '@mui/icons-material/MeetingRoom';
import TimerIcon from '@mui/icons-material/Timer';
import Countdown from '../../components/Countdown';
import type { InterviewCard } from '../../types';

interface Props {
  card: InterviewCard;
  busy: boolean;
  /** Another action (e.g. "Acknowledge all") is running: no button may be pressed. */
  disabled: boolean;
  onAcknowledge: (card: InterviewCard) => void;
  onLeft: (card: InterviewCard) => void;
}

/** A candidate who is over time and whose alert still needs the interviewer. Colour + icon + text, never colour alone. */
export default function PendingAckCard({ card, busy, disabled, onAcknowledge, onLeft }: Props) {
  const a = card.alert!;
  const escalated = !!a.escalatedAt;
  const colour = escalated ? 'error' : 'warning';
  const pct = a.maxReminders > 0 ? Math.min(100, (a.remindersSent / a.maxReminders) * 100) : 0;
  return (
    <Card component="article" aria-label={`Waiting for acknowledgement: ${card.candidateName}`} variant="outlined"
      sx={{ borderWidth: 3, borderColor: `${colour}.main`, bgcolor: escalated ? '#fdecea' : '#fff4e5' }}>
      <CardContent>
        <Stack spacing={1.5}>
          <Box>
            <Typography variant="h6" component="h3">{card.candidateName}</Typography>
            <Typography variant="body2" color="text.primary">{card.position}</Typography>
          </Box>
          <Stack direction="row" spacing={2} flexWrap="wrap" useFlexGap>
            <Typography sx={{ display: 'flex', alignItems: 'center', gap: 0.5 }}>
              <MeetingRoomIcon fontSize="small" aria-hidden /> <span>Room: {card.roomName}</span>
            </Typography>
            <Typography sx={{ display: 'flex', alignItems: 'center', gap: 0.5, fontWeight: 700 }}>
              <TimerIcon fontSize="small" aria-hidden /> <Countdown deadlineAt={card.deadlineAt} />
            </Typography>
          </Stack>
          <Box>
            <Typography variant="body2" sx={{ display: 'flex', alignItems: 'center', gap: 0.5 }}>
              <NotificationsActiveIcon fontSize="small" aria-hidden /> Reminders sent: {a.remindersSent} of {a.maxReminders}
            </Typography>
            <LinearProgress variant="determinate" value={pct} color={colour} aria-hidden sx={{ height: 8, borderRadius: 1, mt: 0.5 }} />
          </Box>
          {escalated && (
            <Typography sx={{ display: 'flex', alignItems: 'center', gap: 0.5, fontWeight: 700, color: 'error.dark' }}>
              <SupportAgentIcon fontSize="small" aria-hidden /> HR has been told
            </Typography>
          )}
          <Button variant="contained" color={colour} size="large" fullWidth disabled={busy || disabled}
            aria-label={`Acknowledge ${card.candidateName}`} onClick={() => onAcknowledge(card)}
            startIcon={busy ? <CircularProgress size={22} color="inherit" aria-hidden /> : <CheckIcon />}
            sx={{ minHeight: 56, fontSize: '1.1rem', fontWeight: 700 }}>
            Acknowledge
          </Button>
          {!card.leftFlag && (
            <Button variant="text" color="inherit" disabled={busy || disabled} onClick={() => onLeft(card)}
              aria-label={`Candidate already left: ${card.candidateName}`} sx={{ minHeight: 48 }}>
              Candidate already left
            </Button>
          )}
        </Stack>
      </CardContent>
    </Card>
  );
}
