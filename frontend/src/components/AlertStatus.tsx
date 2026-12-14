import { Alert } from '@mui/material';
import type { InterviewCard } from '../types';

export interface StatusLine { severity: 'info' | 'warning' | 'error' | 'success'; text: string }

/** What the guard (and interviewer) should read about the overtime alert of one interview. Pure: easy to test. */
export function alertStatusLine(c: Pick<InterviewCard, 'status' | 'canExtend' | 'alert' | 'maxExtensions' | 'extensionsUsed'>): StatusLine | null {
  if (c.status === 'TERMINATED') return { severity: 'error', text: 'Time is over. The candidate must leave now.' };
  if (c.status === 'EXITED') return null;
  const a = c.alert;
  if (c.status !== 'OVERTIME' || !a) return null;
  if (a.status === 'ACKNOWLEDGED') {
    return c.canExtend
      ? { severity: 'success', text: 'Acknowledged — you may extend.' }
      : { severity: 'warning', text: 'Acknowledged. No extensions are left — the candidate must leave.' };
  }
  if (a.emailFailed) return { severity: 'error', text: 'Email to the interviewer failed — call them.' };
  if (a.exhaustedAt) return { severity: 'error', text: 'Unacknowledged — contact HR.' };
  if (a.escalatedAt) return { severity: 'warning', text: 'Interviewer not responding — HR has been told.' };
  return { severity: 'warning', text: 'Waiting for the interviewer to acknowledge…' };
}

export default function AlertStatus({ card }: { card: InterviewCard }) {
  const line = alertStatusLine(card);
  if (!line) return null;
  // role=alert for urgent ones so screen readers announce it; text + severity icon, never colour alone
  return <Alert severity={line.severity} role={line.severity === 'error' ? 'alert' : 'status'}>{line.text}</Alert>;
}
