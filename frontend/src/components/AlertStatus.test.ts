import { alertStatusLine } from './AlertStatus';
import type { AlertInfo } from '../types';

const base: AlertInfo = { id: 'a', status: 'OPEN', openedAt: '', remindersSent: 0, maxReminders: 5, escalatedAt: null, exhaustedAt: null, acknowledgedAt: null, ackMethod: null, emailFailed: false };
const card = (o: object) => ({ status: 'OVERTIME' as const, canExtend: false, maxExtensions: 2, extensionsUsed: 0, alert: base, ...o });

describe('alertStatusLine', () => {
  it('waits for the interviewer', () => expect(alertStatusLine(card({}))?.text).toMatch(/Waiting for the interviewer/));
  it('escalated: interviewer not responding', () => expect(alertStatusLine(card({ alert: { ...base, escalatedAt: 'x' } }))?.text).toMatch(/not responding/));
  it('exhausted: contact HR', () => expect(alertStatusLine(card({ alert: { ...base, escalatedAt: 'x', exhaustedAt: 'y' } }))?.text).toMatch(/contact HR/));
  it('email failed: call them', () => expect(alertStatusLine(card({ alert: { ...base, emailFailed: true } }))?.text).toMatch(/call them/));
  it('acknowledged and extendable', () => expect(alertStatusLine(card({ canExtend: true, alert: { ...base, status: 'ACKNOWLEDGED' } }))?.text).toMatch(/you may extend/));
  it('terminated is the loudest', () => expect(alertStatusLine(card({ status: 'TERMINATED' }))?.severity).toBe('error'));
  it('nothing to show when not overtime', () => expect(alertStatusLine(card({ status: 'IN_INTERVIEW', alert: null }))).toBeNull());
  it('nothing to show after exit', () => expect(alertStatusLine(card({ status: 'EXITED' }))).toBeNull());
});
