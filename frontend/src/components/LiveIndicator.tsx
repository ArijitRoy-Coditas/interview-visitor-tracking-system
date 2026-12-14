import { Chip } from '@mui/material';
import WifiOffIcon from '@mui/icons-material/WifiOff';
import type { LiveState } from '../live/useLiveEvents';

/** Small badge: only visible when live updates are not working (colour + icon + text, never colour alone). */
export default function LiveIndicator({ state }: { state: LiveState }) {
  if (state === 'live') return null;
  if (state === 'connecting') return <Chip size="small" label="Connecting…" role="status" />;
  return <Chip size="small" color="warning" icon={<WifiOffIcon />} label="Live updates offline: refreshing every 15 s" role="status" />;
}
