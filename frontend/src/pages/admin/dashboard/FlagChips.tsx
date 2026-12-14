import { Chip, Stack } from '@mui/material';
import ErrorOutlineIcon from '@mui/icons-material/ErrorOutline';
import NotificationsActiveIcon from '@mui/icons-material/NotificationsActive';
import type { InterviewCard } from '../../../types';
import { REASON_LABEL, type ReviewReason } from './adminTypes';

/** Short, icon + text markers for things an Admin should notice on a row. */
export default function FlagChips({ card, reasons }: { card: InterviewCard; reasons?: ReviewReason[] }) {
  const chips: { key: string; label: string; icon?: React.ReactElement; color: 'warning' | 'error' | 'default' }[] = [];
  if (reasons) for (const r of reasons) chips.push({ key: r, label: REASON_LABEL[r], icon: <ErrorOutlineIcon />, color: r === 'EMAIL_FAILED' || r === 'ALERT_EXHAUSTED' ? 'error' : 'warning' });
  else {
    if (card.alert?.status === 'OPEN') chips.push({ key: 'ack', label: 'Waiting for acknowledgement', icon: <NotificationsActiveIcon />, color: 'warning' });
    if (card.alert?.emailFailed) chips.push({ key: 'mail', label: 'Alert email failed', icon: <ErrorOutlineIcon />, color: 'error' });
    if (card.leftFlag && card.status !== 'EXITED') chips.push({ key: 'left', label: 'Reported as left', color: 'default' });
  }
  if (chips.length === 0) return null;
  return (
    <Stack direction="row" spacing={0.5} useFlexGap flexWrap="wrap" sx={{ mt: 0.5 }}>
      {chips.map((c) => <Chip key={c.key} size="small" variant="outlined" color={c.color} icon={c.icon} label={c.label} />)}
    </Stack>
  );
}
