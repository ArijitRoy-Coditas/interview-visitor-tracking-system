import { Alert, Avatar, Box, Button, Card, CardContent, Chip, CircularProgress, Stack, Typography } from '@mui/material';
import PersonIcon from '@mui/icons-material/Person';
import PlayArrowIcon from '@mui/icons-material/PlayArrow';
import DirectionsWalkIcon from '@mui/icons-material/DirectionsWalk';
import MeetingRoomIcon from '@mui/icons-material/MeetingRoom';
import Countdown from '../../components/Countdown';
import StatusChip from '../../components/StatusChip';
import type { InterviewCard } from '../../types';

export type CardAction = 'start' | 'left' | 'ack';

interface Props {
  card: InterviewCard;
  busy: CardAction | undefined;
  disabled: boolean;
  onStart: (card: InterviewCard) => void;
  onLeft: (card: InterviewCard) => void;
}

/** One of my candidates who is not waiting for an acknowledgement. */
export default function CandidateCard({ card, busy, disabled, onStart, onLeft }: Props) {
  const terminated = card.status === 'TERMINATED';
  const off = disabled || !!busy;
  return (
    <Card component="article" aria-label={`Candidate ${card.candidateName}`} variant="outlined"
      sx={terminated ? { borderWidth: 3, borderColor: 'error.main' } : undefined}>
      <CardContent>
        <Stack spacing={1.5}>
          <Stack direction="row" spacing={2} alignItems="center">
            <Avatar variant="rounded" src={card.photoUrl ?? undefined} alt={`Photo of ${card.candidateName}`} sx={{ width: 72, height: 72 }}>
              <PersonIcon fontSize="large" aria-hidden />
            </Avatar>
            <Box sx={{ minWidth: 0 }}>
              <Typography variant="h6" component="h3" sx={{ overflowWrap: 'anywhere' }}>{card.candidateName}</Typography>
              <Typography variant="body2">{card.position}</Typography>
            </Box>
          </Stack>
          <Stack direction="row" spacing={2} alignItems="center" flexWrap="wrap" useFlexGap>
            <StatusChip status={card.status} />
            <Typography sx={{ display: 'flex', alignItems: 'center', gap: 0.5 }}>
              <MeetingRoomIcon fontSize="small" aria-hidden /> <span>Room: {card.roomName}</span>
            </Typography>
            {!terminated && <Typography sx={{ fontWeight: 700 }}><Countdown deadlineAt={card.deadlineAt} /></Typography>}
          </Stack>
          {card.status === 'EXTENDED' && (
            <Typography variant="body2">Extension {card.extensionsUsed} of {card.maxExtensions} in use</Typography>
          )}
          {card.status === 'OVERTIME' && card.alert?.status === 'ACKNOWLEDGED' && (
            <Typography variant="body2">You acknowledged this overtime.</Typography>
          )}
          {terminated && <Alert severity="error" role="alert">Time is over — candidate must leave</Alert>}
          <Stack direction="row" spacing={1} flexWrap="wrap" useFlexGap alignItems="center">
            {card.status === 'CHECKED_IN' && (
              <Button variant="contained" size="large" disabled={off} onClick={() => onStart(card)} aria-label={`Start interview: ${card.candidateName}`}
                startIcon={busy === 'start' ? <CircularProgress size={20} color="inherit" aria-hidden /> : <PlayArrowIcon />} sx={{ minHeight: 48 }}>
                Start interview
              </Button>
            )}
            {card.leftFlag ? (
              <Chip icon={<DirectionsWalkIcon />} label="You reported: left" color="info" variant="outlined" />
            ) : card.status !== 'EXITED' && (
              <Button variant="outlined" color="inherit" disabled={off} onClick={() => onLeft(card)} aria-label={`Candidate already left: ${card.candidateName}`}
                startIcon={busy === 'left' ? <CircularProgress size={20} color="inherit" aria-hidden /> : <DirectionsWalkIcon />} sx={{ minHeight: 48 }}>
                Candidate already left
              </Button>
            )}
          </Stack>
        </Stack>
      </CardContent>
    </Card>
  );
}
