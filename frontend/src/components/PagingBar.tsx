import { Box, Button, Typography } from '@mui/material';

interface Props {
  page: number;
  size: number;
  total: number;
  onPage: (page: number) => void;
}

/** Previous/next paging with a "from-to of total" summary (server-side paging, 0-based page). */
export default function PagingBar({ page, size, total, onPage }: Props) {
  const from = total === 0 ? 0 : page * size + 1;
  const to = Math.min(total, (page + 1) * size);
  const last = Math.max(0, Math.ceil(total / size) - 1);
  return (
    <Box component="nav" aria-label="Paging" sx={{ display: 'flex', alignItems: 'center', gap: 1, justifyContent: 'flex-end', flexWrap: 'wrap', py: 1 }}>
      <Typography variant="body2" aria-live="polite">{from}-{to} of {total}</Typography>
      <Button onClick={() => onPage(page - 1)} disabled={page <= 0} sx={{ minHeight: 44, minWidth: 44 }}>Previous</Button>
      <Button onClick={() => onPage(page + 1)} disabled={page >= last} sx={{ minHeight: 44, minWidth: 44 }}>Next</Button>
    </Box>
  );
}
