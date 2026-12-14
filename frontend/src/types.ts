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
  position: string;
  interviewerId: string;
  interviewerName: string;
  roomId: string;
  roomName: string;
  status: InterviewStatus;
  allottedMinutes: number;
  extensionsUsed: number;
  maxExtensions: number;
  currentCycleNo: number;
  deadlineAt: string;
  checkedInAt: string;
  startedAt: string | null;
  overtimeStartedAt: string | null;
  terminatedAt: string | null;
  exitedAt: string | null;
  exitType: 'NORMAL' | 'AUTO_CLOSED' | 'ADMIN_FORCED' | null;
  exitTimeBackdated: boolean;
  leftFlag: boolean;
  canExtend: boolean;
  extendBlockedReason: string | null;
  alert: AlertInfo | null;
  photoUrl: string | null;
  serverNow: string;
  version: number;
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

export type Role = 'GUARD' | 'INTERVIEWER' | 'ADMIN';

export interface Me {
  id: string;
  name: string;
  email: string;
  role: Role;
  mustChangePassword: boolean;
}
