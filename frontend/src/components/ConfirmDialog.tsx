import type { ReactNode } from 'react';
import { Button, Dialog, DialogActions, DialogContent, DialogContentText, DialogTitle } from '@mui/material';
import ErrorNote from './ErrorNote';

interface Props {
  open: boolean;
  title: string;
  children: ReactNode;
  confirmLabel: string;
  /** Use for destructive actions. */
  danger?: boolean;
  busy?: boolean;
  /** Server error to show inside the dialog (it stays open so the user can read it). */
  error?: unknown;
  onConfirm: () => void;
  onClose: () => void;
}

/** Keyboard-operable confirm dialog (Esc cancels, focus is trapped by MUI). */
export default function ConfirmDialog({ open, title, children, confirmLabel, danger, busy, error, onConfirm, onClose }: Props) {
  return (
    <Dialog open={open} onClose={busy ? undefined : onClose} aria-labelledby="confirm-title" aria-describedby="confirm-body" maxWidth="xs" fullWidth>
      <DialogTitle id="confirm-title">{title}</DialogTitle>
      <DialogContent>
        <DialogContentText id="confirm-body" component="div" sx={{ mb: error ? 2 : 0 }}>{children}</DialogContentText>
        <ErrorNote error={error} />
      </DialogContent>
      <DialogActions sx={{ px: 3, pb: 2 }}>
        <Button onClick={onClose} disabled={busy} sx={{ minHeight: 44 }}>Cancel</Button>
        <Button onClick={onConfirm} disabled={busy} variant="contained" color={danger ? 'error' : 'primary'} sx={{ minHeight: 44 }}>{confirmLabel}</Button>
      </DialogActions>
    </Dialog>
  );
}
