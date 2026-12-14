export type InterviewStatus = 'CHECKED_IN' | 'IN_INTERVIEW' | 'OVERTIME' | 'EXTENDED' | 'TERMINATED' | 'EXITED';

export interface AlertInfo {
  id: string;
  status: 'OPEN' | 'ACKNOWLEDGED' | 'CLOSED';
  openedAt: string;
  remindersSent: number;
  maxReminders: number;
  escalatedAt: string | null;
  exhaustedAt: string | null;
  acknowledgedAt: string | null;
  ackMethod: string | null;
  emailFailed: boolean;
}

export interface InterviewCard {
  id: string;
  ref: string;
  candidateName: string;
  status: InterviewStatus;
  extensionsUsed: number;
  maxExtensions: number;
  canExtend: boolean;
  extendBlockedReason: string | null;
  alert: AlertInfo | null;
}

export type AckState = 'OPEN' | 'ALREADY_ACKNOWLEDGED' | 'OUTDATED' | 'EXITED' | 'TERMINATED' | 'EXPIRED' | 'LOGIN_REQUIRED';

export interface AckPreview {
  state: AckState;
  candidateName: string;
  room: string;
  ref: string;
  overBySeconds: number;
  others: { candidateName: string; room: string; ref: string; overBySeconds: number }[];
}

export interface AckResult {
  result: AckState | 'ACKNOWLEDGED' | 'LOGIN_REQUIRED' | 'EXPIRED';
  alsoAcknowledged?: number;
}
