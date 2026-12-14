import { Chip } from '@mui/material';
import CheckCircleIcon from '@mui/icons-material/CheckCircle';
import ErrorIcon from '@mui/icons-material/Error';
import ScheduleIcon from '@mui/icons-material/Schedule';
import SendIcon from '@mui/icons-material/Send';
import SkipNextIcon from '@mui/icons-material/SkipNext';

export const EMAIL_STATUSES = ['PENDING', 'SENDING', 'SENT', 'FAILED', 'SUPERSEDED'] as const;
export type EmailStatus = typeof EMAIL_STATUSES[number];

export const EMAIL_STATUS_LABEL: Record<EmailStatus, string> = { PENDING: 'Pending', SENDING: 'Sending', SENT: 'Sent', FAILED: 'Failed', SUPERSEDED: 'Superseded' };

const LOOK = {
  PENDING: { color: 'info', icon: <ScheduleIcon /> },
  SENDING: { color: 'info', icon: <SendIcon /> },
  SENT: { color: 'success', icon: <CheckCircleIcon /> },
  FAILED: { color: 'error', icon: <ErrorIcon /> },
  SUPERSEDED: { color: 'default', icon: <SkipNextIcon /> },
} as const;

/** Colour + icon + text for an email status. */
export default function EmailStatusChip({ status }: { status: string }) {
  const look = LOOK[status as EmailStatus] ?? { color: 'default' as const, icon: undefined };
  return <Chip size="small" color={look.color} variant={status === 'FAILED' ? 'filled' : 'outlined'} icon={look.icon} label={EMAIL_STATUS_LABEL[status as EmailStatus] ?? status} />;
}
