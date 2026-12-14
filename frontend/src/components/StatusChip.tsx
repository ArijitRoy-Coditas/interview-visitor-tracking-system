import { Chip } from '@mui/material';
import CheckCircleIcon from '@mui/icons-material/CheckCircle';
import HourglassTopIcon from '@mui/icons-material/HourglassTop';
import LoginIcon from '@mui/icons-material/Login';
import LogoutIcon from '@mui/icons-material/Logout';
import ScheduleIcon from '@mui/icons-material/Schedule';
import BlockIcon from '@mui/icons-material/Block';
import type { InterviewStatus } from '../types';

export const STATUS_LABEL: Record<InterviewStatus, string> = {
  CHECKED_IN: 'CHECKED IN', IN_INTERVIEW: 'IN INTERVIEW', OVERTIME: 'OVERTIME', EXTENDED: 'EXTENDED', TERMINATED: 'TERMINATED', EXITED: 'EXITED',
};

const LOOK = {
  CHECKED_IN: { color: 'info', icon: <LoginIcon /> },
  IN_INTERVIEW: { color: 'success', icon: <CheckCircleIcon /> },
  OVERTIME: { color: 'warning', icon: <HourglassTopIcon /> },
  EXTENDED: { color: 'warning', icon: <ScheduleIcon /> },
  TERMINATED: { color: 'error', icon: <BlockIcon /> },
  EXITED: { color: 'default', icon: <LogoutIcon /> },
} as const;

/** Colour + icon + text: status is never shown by colour alone. */
export default function StatusChip({ status }: { status: InterviewStatus }) {
  const look = LOOK[status];
  return <Chip size="small" variant={status === 'TERMINATED' ? 'filled' : 'outlined'} color={look.color} icon={look.icon} label={STATUS_LABEL[status]} />;
}
