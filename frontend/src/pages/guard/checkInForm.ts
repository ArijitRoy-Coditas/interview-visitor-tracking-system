// Pure helpers for the check-in form: validation that mirrors the server rules (CheckInRequest / CheckInService).

export const ID_TYPES: { value: string; label: string }[] = [
  { value: 'AADHAAR', label: 'Aadhaar' },
  { value: 'PAN', label: 'PAN' },
  { value: 'PASSPORT', label: 'Passport' },
  { value: 'DRIVING_LICENCE', label: 'Driving licence' },
  { value: 'VOTER_ID', label: 'Voter ID' },
  { value: 'COMPANY_ID', label: 'Company ID' },
  { value: 'OTHER', label: 'Other' },
];

export const MIN_MINUTES = 5, MAX_MINUTES = 480;

export interface CheckInValues {
  fullName: string;
  phone: string;
  email: string;
  position: string;
  idProofType: string;
  idProofNumber: string;
  interviewerId: string;
  roomId: string;
  allottedMinutes: string;
  noticeAcknowledged: boolean;
  hasPhoto: boolean;
}

export type FieldKey = Exclude<keyof CheckInValues, 'hasPhoto'> | 'photo';
export type Errors = Partial<Record<FieldKey, string>>;

export const emptyValues = (): CheckInValues => ({
  fullName: '', phone: '', email: '', position: '', idProofType: '', idProofNumber: '',
  interviewerId: '', roomId: '', allottedMinutes: '', noticeAcknowledged: false, hasPhoto: false,
});

/** Same normalisation as the server: drop spaces, dashes and brackets; optional leading +; 7-15 digits. */
export function normalisePhone(raw: string): string { return raw.trim().replace(/[\s()-]/g, ''); }
export function isPhoneValid(raw: string): boolean { return /^\+?\d{7,15}$/.test(normalisePhone(raw)); }
export const isEmailValid = (raw: string) => /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(raw.trim());

export function validateCheckIn(v: CheckInValues): Errors {
  const e: Errors = {};
  const name = v.fullName.trim();
  if (!name) e.fullName = 'Enter the candidate’s full name.';
  else if (name.length < 2 || name.length > 100) e.fullName = 'Name must be 2 to 100 characters.';
  if (!v.phone.trim()) e.phone = 'Enter a phone number.';
  else if (v.phone.trim().length > 30 || !isPhoneValid(v.phone)) e.phone = 'Phone must have 7 to 15 digits (an optional + at the start is fine).';
  if (!v.email.trim()) e.email = 'Enter an email address.';
  else if (v.email.trim().length > 200 || !isEmailValid(v.email)) e.email = 'Enter a valid email address.';
  if (!v.position.trim()) e.position = 'Enter the position applied for.';
  else if (v.position.trim().length > 100) e.position = 'Position can have at most 100 characters.';
  if (v.idProofNumber.trim().length > 50) e.idProofNumber = 'ID number can have at most 50 characters.';
  if (!v.interviewerId) e.interviewerId = 'Choose an interviewer.';
  if (!v.roomId) e.roomId = 'Choose a room.';
  const m = v.allottedMinutes.trim();
  if (!/^\d+$/.test(m) || Number(m) < MIN_MINUTES || Number(m) > MAX_MINUTES) e.allottedMinutes = `Enter whole minutes between ${MIN_MINUTES} and ${MAX_MINUTES}.`;
  if (!v.hasPhoto) e.photo = 'A photo is required.';
  if (!v.noticeAcknowledged) e.noticeAcknowledged = 'Tick this once the candidate has been informed.';
  return e;
}

export interface CheckInBody {
  clientRequestId: string;
  fullName: string;
  phone: string;
  email: string;
  idProofType?: string;
  idProofNumber?: string;
  position: string;
  interviewerId: string;
  roomId: string;
  allottedMinutes: number;
  confirmRoomConflict: boolean;
  noticeAcknowledged: true;
}

export function buildBody(v: CheckInValues, clientRequestId: string, confirmRoomConflict: boolean): CheckInBody {
  return {
    clientRequestId,
    fullName: v.fullName.trim(),
    phone: v.phone.trim(),
    email: v.email.trim(),
    ...(v.idProofType ? { idProofType: v.idProofType } : {}),
    ...(v.idProofNumber.trim() ? { idProofNumber: v.idProofNumber.trim() } : {}),
    position: v.position.trim(),
    interviewerId: v.interviewerId,
    roomId: v.roomId,
    allottedMinutes: Number(v.allottedMinutes),
    confirmRoomConflict,
    noticeAcknowledged: true,
  };
}

/** multipart: part `data` = JSON with content type application/json, part `photo` = the JPEG. */
export function buildFormData(body: CheckInBody, photo: Blob): FormData {
  const fd = new FormData();
  fd.append('data', new Blob([JSON.stringify(body)], { type: 'application/json' }));
  fd.append('photo', photo, 'photo.jpg');
  return fd;
}

/** crypto.randomUUID needs a secure context; fall back to getRandomValues so an http dev box still works. */
export function newRequestId(): string {
  const c = globalThis.crypto;
  if (c?.randomUUID) return c.randomUUID();
  const b = c.getRandomValues(new Uint8Array(16));
  b[6] = (b[6] & 0x0f) | 0x40;
  b[8] = (b[8] & 0x3f) | 0x80;
  const h = Array.from(b, (x) => x.toString(16).padStart(2, '0')).join('');
  return `${h.slice(0, 8)}-${h.slice(8, 12)}-${h.slice(12, 16)}-${h.slice(16, 20)}-${h.slice(20)}`;
}
