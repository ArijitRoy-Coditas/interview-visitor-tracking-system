import { useEffect, useState } from 'react';
import { Box, Typography } from '@mui/material';
import BlockIcon from '@mui/icons-material/Block';
import type { InterviewCard } from '../../types';

/** Height of the app bar above us, so the sticky banner sits right under it (the bar wraps on phones). */
function useAppBarHeight(): number {
  const [h, setH] = useState(0);
  useEffect(() => {
    const measure = () => setH(document.querySelector<HTMLElement>('header')?.offsetHeight ?? 0);
    measure();
    window.addEventListener('resize', measure);
    return () => window.removeEventListener('resize', measure);
  }, []);
  return h;
}

/**
 * Sticky, full-width red alert listing every TERMINATED candidate. It is derived from the data, so it stays until the
 * candidate is marked exited (and shows again after a reload / re-login).
 */
export default function TerminatedBanner({ cards }: { cards: InterviewCard[] }) {
  const top = useAppBarHeight();
  if (cards.length === 0) return null;
  return (
    <Box role="alert" aria-live="assertive" data-testid="terminated-banner"
      sx={{
        position: 'sticky', top, zIndex: 1000, mb: 2, p: 2, borderRadius: 1, color: '#fff', bgcolor: '#b71c1c', boxShadow: 4,
        '@keyframes pulse': { '0%, 100%': { boxShadow: '0 0 0 0 rgba(183,28,28,0.7)' }, '50%': { boxShadow: '0 0 0 12px rgba(183,28,28,0)' } },
        animation: 'pulse 1.6s infinite',
        '@media (prefers-reduced-motion: reduce)': { animation: 'none' },
      }}>
      {cards.map((c) => (
        <Typography key={c.id} component="p" variant="h6" sx={{ display: 'flex', alignItems: 'center', gap: 1, fontWeight: 700, m: 0 }}>
          <BlockIcon aria-hidden="true" />
          <span>TERMINATED — {c.candidateName} ({c.roomName}): candidate must leave now</span>
        </Typography>
      ))}
    </Box>
  );
}
