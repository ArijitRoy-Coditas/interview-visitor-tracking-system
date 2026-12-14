import type { InterviewCard } from '../../../types';

/** GET /api/admin/dashboard */
export interface Kpis {
  insideNow: number;
  overtime: number;
  terminated: number;
  checkInsToday: number;
  emailsFailed: number;
  unacknowledgedAlerts: number;
  serverNow: string;
}

export interface Paged<T> { items: T[]; total: number; page: number; size: number }

export type ReviewReason = 'AUTO_CLOSED' | 'ADMIN_FORCED' | 'BACKDATED_EXIT' | 'ALERT_EXHAUSTED' | 'EMAIL_FAILED';
export interface ReviewItem { card: InterviewCard; reasons: ReviewReason[] }

export const REASON_LABEL: Record<ReviewReason, string> = {
  AUTO_CLOSED: 'Auto-closed at end of day',
  ADMIN_FORCED: 'Closed by an Admin',
  BACKDATED_EXIT: 'Exit time back-dated',
  ALERT_EXHAUSTED: 'Interviewer never answered',
  EMAIL_FAILED: 'Email failed',
};

/** GET /api/admin/interviews/{id} */
export interface AdminDetail {
  card: InterviewCard;
  candidate: { phone?: string; email?: string; idProofType?: string; idProofLast4?: string; purged: boolean };
  checkedInBy?: string;
  exitedBy?: string;
  exitNote?: string;
  extensions: { extensionNo: number; minutes: number; extendedBy: string; extendedAt: string; previousDeadline: string; newDeadline: string }[];
  alerts: {
    id: string; cycleNo: number; status: string; openedAt: string; closedAt?: string; closeReason?: string; remindersSent: number; maxReminders: number;
    escalatedAt?: string; exhaustedAt?: string; acknowledgedAt?: string; acknowledgedBy?: string; ackMethod?: string;
  }[];
  emails: { id: string; type: string; status: string; to?: string; subject: string; attempts: number; createdAt: string; sentAt?: string }[];
}
