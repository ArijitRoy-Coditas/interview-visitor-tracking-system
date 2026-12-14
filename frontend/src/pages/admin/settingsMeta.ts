// Human labels, help text and grouping for the admin-editable settings (keys come from the backend's SettingKey catalogue).

export interface SettingInfo {
  key: string;
  type: 'INT' | 'BOOL' | 'TIME' | 'TZ' | 'ENUM' | 'EMAILS';
  value: string | null;
  default: string;
  min?: number;
  max?: number;
  allowed?: string[];
}

export interface SettingText { label: string; help: string; unit?: string }

export const SETTING_TEXT: Record<string, SettingText> = {
  default_interview_minutes: { label: 'Default interview length', unit: 'minutes', help: 'Time allotted to a new interview unless the guard changes it at check-in.' },
  extension_minutes: { label: 'Length of each extension', unit: 'minutes', help: 'How much time one extension adds to the deadline.' },
  max_extensions: { label: 'Maximum extensions per interview', help: 'How many times the guard may extend one interview. 0 means no extensions at all.' },
  auto_start_minutes: { label: 'Auto-start after check-in', unit: 'minutes', help: 'If the interviewer has not pressed Start this long after check-in, the timer starts by itself. 0 starts it immediately.' },
  room_double_booking: { label: 'Room already in use', help: 'WARN lets the guard confirm and continue; BLOCK refuses a check-in into a room that is in use.' },
  reminder_interval_seconds: { label: 'Reminder interval', unit: 'seconds', help: 'Time between reminder emails to the interviewer while an overtime alert is not acknowledged.' },
  max_reminders: { label: 'Maximum reminders per alert', help: 'After this many reminders the alert is marked exhausted and admins are told.' },
  escalate_after_reminders: { label: 'Escalate after reminders', help: 'After this many unanswered reminders the escalation emails are sent. Must not be greater than the maximum reminders.' },
  escalation_emails: { label: 'Escalation email addresses', help: 'Extra recipients for escalations, separated by commas. Active admins are always included.' },
  notify_admin_on_terminate: { label: 'Tell admins when an interview is terminated', help: 'Send an information email to the admins when the last deadline passes and the candidate must leave.' },
  ack_requires_login: { label: 'Acknowledge link requires login', help: 'When on, the interviewer must sign in before the email acknowledge link works.' },
  eod_close_time: { label: 'End-of-day auto-close time', help: 'Interviews still open at this local time are closed automatically and flagged for review.' },
  company_timezone: { label: 'Company timezone', help: 'IANA name such as Asia/Kolkata. Defines "today", the end-of-day time and report dates.' },
  retention_days: { label: 'Keep candidate data for', unit: 'days', help: 'Candidate personal data and photos are removed this many days after the interview.' },
  audit_retention_days: { label: 'Keep audit log for', unit: 'days', help: 'Audit entries older than this are purged.' },
  session_idle_minutes: { label: 'Sign out after inactivity', unit: 'minutes', help: 'Idle sessions end after this long.' },
};

export interface SettingGroup { title: string; keys: string[] }

export const SETTING_GROUPS: SettingGroup[] = [
  { title: 'Interview time & extensions', keys: ['default_interview_minutes', 'extension_minutes', 'max_extensions', 'auto_start_minutes', 'room_double_booking'] },
  { title: 'Alerts & escalation', keys: ['reminder_interval_seconds', 'max_reminders', 'escalate_after_reminders', 'escalation_emails', 'notify_admin_on_terminate', 'ack_requires_login'] },
  { title: 'Day & timezone', keys: ['eod_close_time', 'company_timezone'] },
  { title: 'Privacy & sessions', keys: ['retention_days', 'audit_retention_days', 'session_idle_minutes'] },
];

const EMAIL_RE = /^[^@\s]+@[^@\s]+\.[^@\s]+$/;

/** Client-side check mirroring the server's SettingKey.validate; returns an error message or ''. */
export function validateSetting(s: SettingInfo, raw: string): string {
  const v = raw.trim();
  switch (s.type) {
    case 'INT': {
      if (!/^-?\d+$/.test(v)) return 'Enter a whole number.';
      const n = Number(v);
      if (s.min !== undefined && s.max !== undefined && (n < s.min || n > s.max)) return `Must be between ${s.min} and ${s.max}.`;
      return '';
    }
    case 'BOOL': return v === 'true' || v === 'false' ? '' : 'Must be on or off.';
    case 'TIME': return /^([01]\d|2[0-3]):[0-5]\d(:[0-5]\d)?$/.test(v) ? '' : 'Enter a time as HH:MM.';
    case 'TZ':
      try { new Intl.DateTimeFormat('en', { timeZone: v }); return v ? '' : 'Enter a timezone.'; } catch { return 'Unknown timezone (e.g. Asia/Kolkata).'; }
    case 'ENUM': return s.allowed?.includes(v) ? '' : `Must be one of ${s.allowed?.join(', ')}.`;
    case 'EMAILS': {
      if (!v) return '';
      const bad = v.split(/[,;\s]+/).filter(Boolean).find((e) => !EMAIL_RE.test(e));
      return bad ? `"${bad}" is not a valid email address.` : '';
    }
  }
}
