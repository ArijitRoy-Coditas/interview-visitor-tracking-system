import type { ReactNode } from 'react';
import { Container, Paper, Typography } from '@mui/material';

/** Centered card used by the logged-out screens (login, forgot/set/change password). */
export default function AuthLayout({ title, children }: { title: string; children: ReactNode }) {
  return (
    <Container maxWidth="xs" sx={{ py: 6 }}>
      <Typography variant="overline" color="text.secondary" component="p">Interview Visitor Tracker</Typography>
      <Paper sx={{ p: 3 }}>
        <Typography variant="h5" component="h1" gutterBottom>{title}</Typography>
        {children}
      </Paper>
    </Container>
  );
}
