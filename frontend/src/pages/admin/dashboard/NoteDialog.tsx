import { useEffect, useState, type ReactNode } from 'react';
import { Button, Dialog, DialogActions, DialogContent, DialogContentText, DialogTitle, TextField } from '@mui/material';
import ErrorNote from '../../../components/ErrorNote';

interface Props {
  open: boolean;
  title: string;
  children: ReactNode;
  noteLabel: string;
  confirmLabel: string;
  danger?: boolean;
  busy?: boolean;
  error?: unknown;
  /** Fewest characters (after trimming) the reason must have; default 1. */
  minLength?: number;
  onConfirm: (note: string) => void;
  onClose: () => void;
}

/** Confirm dialog with a mandatory reason (the server refuses a blank note too and writes it to the audit log). */
export default function NoteDialog({ open, title, children, noteLabel, confirmLabel, danger, busy, error, minLength = 1, onConfirm, onClose }: Props) {
  const [note, setNote] = useState('');
  useEffect(() => { if (open) setNote(''); }, [open]);
  const ok = note.trim().length >= minLength;
  return (
    <Dialog open={open} onClose={busy ? undefined : onClose} aria-labelledby="note-title" aria-describedby="note-body" maxWidth="sm" fullWidth>
      <DialogTitle id="note-title">{title}</DialogTitle>
      <DialogContent>
        <DialogContentText id="note-body" component="div" sx={{ mb: 2 }}>{children}</DialogContentText>
        <TextField autoFocus required multiline minRows={2} fullWidth label={noteLabel} value={note} onChange={(e) => setNote(e.target.value)} inputProps={{ maxLength: 500 }}
          helperText={minLength > 1 ? `At least ${minLength} characters. Recorded in the audit log.` : undefined} />
        <ErrorNote error={error} />
      </DialogContent>
      <DialogActions sx={{ px: 3, pb: 2 }}>
        <Button onClick={onClose} disabled={busy} sx={{ minHeight: 44 }}>Cancel</Button>
        <Button onClick={() => onConfirm(note.trim())} disabled={busy || !ok} variant="contained" color={danger ? 'error' : 'primary'} sx={{ minHeight: 44 }}>{confirmLabel}</Button>
      </DialogActions>
    </Dialog>
  );
}
