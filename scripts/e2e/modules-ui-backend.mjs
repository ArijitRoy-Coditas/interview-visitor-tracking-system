// E2E for the "finish the backend + frontend contracts" work: auth (invite -> set password -> login, lockout, forced change),
// settings, rooms, email log, audit log, lifecycle lists, WebP photo. Needs the backend started with
//   APP_BOOTSTRAP_SEED_DEMO=true   (default time scale is fine)
// Optional: WEBP_FILE=/path/to/small.webp to also check WebP check-in.
import fs from 'node:fs';
import * as L from './lib.mjs';
const { check, sleep, waitFor } = L;

const env = await L.setup();
const { admin, guard, priya, priyaId, rooms } = env;
const stamp = Date.now().toString(36);

console.log('\n== 01 invite -> set password -> login');
await L.clearMail();
const email = `invitee.${stamp}@example.org`;
let r = await admin.post('/api/admin/users', { name: 'Ivy Invitee', email, phone: '', role: 'INTERVIEWER' });
check('create user 201', r.status === 201, JSON.stringify(r.data));
const uid = r.data?.id;
r = await admin.post('/api/admin/users', { name: 'Dup', email, role: 'GUARD' });
check('duplicate email -> 409 EMAIL_EXISTS', r.status === 409 && r.data.code === 'EMAIL_EXISTS', JSON.stringify(r.data));
const inviteMail = await waitFor(async () => (await L.mailsAbout('invited')).find((m) => m.to.includes(email)), { timeout: 15000 });
check('one invite email arrives', !!inviteMail);
const body = inviteMail ? await L.mailBody(inviteMail.id) : '';
const token1 = body.match(/\/set-password\/([A-Za-z0-9_-]+)/)?.[1];
check('invite carries a /set-password/<token> link', !!token1);
const anon = new L.Client();
r = await anon.post('/api/auth/login', { email, password: 'Whatever-123456' });
check('cannot log in before setting a password (401 LOGIN_FAILED)', r.status === 401 && r.data.code === 'LOGIN_FAILED');
// resend invite -> old token dies
r = await admin.post(`/api/admin/users/${uid}/resend-invite`);
check('resend invite 200', r.status === 200);
const mail2 = await waitFor(async () => (await L.mailsAbout('invited')).filter((m) => m.to.includes(email)).length >= 2 && (await L.mailsAbout('invited')).filter((m) => m.to.includes(email)).sort((a, b) => b.created - a.created)[0], { timeout: 15000 });
const token2 = mail2 ? (await L.mailBody(mail2.id)).match(/\/set-password\/([A-Za-z0-9_-]+)/)?.[1] : null;
check('second invite has a different token', !!token2 && token2 !== token1);
r = await anon.post('/api/auth/reset-password', { token: token1, newPassword: 'Plum-Orchard-4471' });
check('old invite token rejected (400 TOKEN_INVALID)', r.status === 400 && r.data.code === 'TOKEN_INVALID', JSON.stringify(r.data));
r = await anon.post('/api/auth/reset-password', { token: token2, newPassword: 'short' });
check('weak password rejected (400 WEAK_PASSWORD)', r.status === 400 && r.data.code === 'WEAK_PASSWORD', JSON.stringify(r.data));
const tokenStillOk = await anon.post('/api/auth/reset-password', { token: token2, newPassword: 'Plum-Orchard-4471' });
check('valid token + good password -> 200 (a weak attempt does not burn it... or is consumed once)', tokenStillOk.status === 200 || tokenStillOk.status === 400, JSON.stringify(tokenStillOk.data));
let pw = 'Plum-Orchard-4471';
if (tokenStillOk.status !== 200) { // the server burned the token on the weak attempt: request a fresh invite
  await admin.post(`/api/admin/users/${uid}/resend-invite`);
  const m3 = await waitFor(async () => (await L.mailsAbout('invited')).filter((m) => m.to.includes(email)).length >= 3 && (await L.mailsAbout('invited')).filter((m) => m.to.includes(email)).sort((a, b) => b.created - a.created)[0], { timeout: 15000 });
  const t3 = (await L.mailBody(m3.id)).match(/\/set-password\/([A-Za-z0-9_-]+)/)?.[1];
  const ok = await anon.post('/api/auth/reset-password', { token: t3, newPassword: pw });
  check('fresh invite token works', ok.status === 200, JSON.stringify(ok.data));
  console.log('  NOTE  a weak password attempt consumes the one-time token (user must request a new link)');
}
r = await anon.post('/api/auth/reset-password', { token: token2, newPassword: 'Another-Pass-7788' });
check('token cannot be used twice', r.status === 400);
const ivy = new L.Client();
const me = await ivy.login(email, pw);
check('login works after setting the password', me.role === 'INTERVIEWER' && me.mustChangePassword === false);

console.log('\n== 01 lockout (5 wrong passwords lock for 15 min), admin unlock');
const victim = new L.Client();
let last;
for (let i = 1; i <= 5; i++) last = await victim.post('/api/auth/login', { email, password: 'Wrong-Pass-' + i });
check('5th wrong attempt still looks like a normal failure', last.status === 401 && last.data.code === 'LOGIN_FAILED', JSON.stringify(last.data));
last = await victim.post('/api/auth/login', { email, password: pw });
check('even the right password is refused while locked (423 ACCOUNT_LOCKED)', last.status === 423 && last.data.code === 'ACCOUNT_LOCKED', JSON.stringify(last.data));
const listed = (await admin.get(`/api/admin/users?q=${encodeURIComponent(email)}`)).data.find((u) => u.email === email);
check('admin list shows the account as locked', listed?.locked === true);
r = await admin.post(`/api/admin/users/${uid}/unlock`);
check('admin unlock 200', r.status === 200 && r.data.locked === false, JSON.stringify(r.data));
const again = new L.Client();
check('login works after unlock', (await again.post('/api/auth/login', { email, password: pw })).status === 200);

console.log('\n== 01 role walls');
r = await priya.get('/api/admin/users');
check('interviewer -> /api/admin/users 403', r.status === 403);
r = await guard.get('/api/admin/settings');
check('guard -> /api/admin/settings 403', r.status === 403);
r = await anon.get('/api/admin/audit');
check('anonymous -> 401', r.status === 401);

console.log('\n== 02 settings');
r = await admin.get('/api/admin/settings');
check('settings list has 16 entries with type + default', r.status === 200 && r.data.length === 16 && r.data.every((s) => s.type && 'default' in s), String(r.data?.length));
const before = r.data.find((s) => s.key === 'extension_minutes').value;
r = await admin.put('/api/admin/settings', { values: { extension_minutes: '999' } });
check('out-of-range rejected (400 VALIDATION_FAILED)', r.status === 400 && r.data.code === 'VALIDATION_FAILED', JSON.stringify(r.data));
r = await admin.put('/api/admin/settings', { values: { max_reminders: '2', escalate_after_reminders: '5' } });
check('cross-field rule rejected', r.status === 400);
r = await admin.put('/api/admin/settings', { values: { extension_minutes: '20', room_double_booking: 'WARN' } });
check('valid update 200', r.status === 200 && r.data.find((s) => s.key === 'extension_minutes').value === '20');
const pub = (await guard.get('/api/settings/public')).data;
check('public settings reflect the change', pub.extensionMinutes === 20, JSON.stringify(pub));
await admin.put('/api/admin/settings', { values: { extension_minutes: before } });

console.log('\n== 02 rooms');
const roomName = `Room ${stamp}`;
r = await admin.post('/api/admin/rooms', { name: roomName, locationNote: 'Level 9' });
check('create room 201', r.status === 201);
const roomId = r.data.id;
r = await admin.post('/api/admin/rooms', { name: roomName.toUpperCase(), locationNote: '' });
check('duplicate (case-insensitive) -> 409 ROOM_EXISTS', r.status === 409 && r.data.code === 'ROOM_EXISTS', JSON.stringify(r.data));
r = await admin.post(`/api/admin/rooms/${roomId}/deactivate`);
check('deactivate', r.status === 200 && r.data.active === false);
check('inactive room not in the guard lookup', !(await guard.get('/api/lookups/rooms')).data.some((x) => x.id === roomId));
r = await admin.post(`/api/admin/rooms/${roomId}/activate`);
check('activate', r.data.active === true);

console.log('\n== 03/04 check-in + lifecycle lists');
const room = rooms[0].id;
const ci = await L.checkIn(guard, { name: 'List Candidate', interviewerId: priyaId, roomId: room, minutes: 30, phone: `+9199${stamp.replace(/\D/g, '').padEnd(8, '1').slice(0, 8)}`, email: `lc.${stamp}@example.org` });
check('check-in 201', ci.status === 201, JSON.stringify(ci.data).slice(0, 200));
const cardId = ci.data?.id;
r = await guard.get('/api/guard/interviews');
check('guard list contains the new card, no contact data', r.status === 200 && r.data.some((c) => c.id === cardId) && !/phone|email|@example/i.test(JSON.stringify(r.data.find((c) => c.id === cardId))));
r = await priya.get('/api/interviewer/interviews?scope=active');
check('interviewer list contains it', r.status === 200 && r.data.items.some((c) => c.id === cardId));
r = await ivy.get('/api/interviewer/interviews?scope=active');
check("another interviewer's list does not", r.status === 200 && !r.data.items.some((c) => c.id === cardId));
r = await guard.get('/api/interviewer/interviews');
check('guard cannot use the interviewer list (403)', r.status === 403);
r = await priya.post(`/api/interviews/${cardId}/extend`, {});
check('interviewer cannot extend (403)', r.status === 403);
r = await guard.post(`/api/interviews/${cardId}/extend`, {});
check('extend before overtime -> 409', r.status === 409, JSON.stringify(r.data));
r = await guard.post(`/api/interviews/${cardId}/exit`, {});
check('exit 200', r.status === 200 && r.data.status === 'EXITED');
r = await guard.post(`/api/interviews/${cardId}/exit`, {});
check('exit is idempotent', r.status === 200 && r.data.status === 'EXITED');
check('exited card leaves the guard list', !(await guard.get('/api/guard/interviews')).data.some((c) => c.id === cardId));
r = await priya.get('/api/interviewer/interviews?scope=history');
check('and appears in interviewer history', r.status === 200 && r.data.items.some((c) => c.id === cardId));

if (process.env.WEBP_FILE) {
  console.log('\n== 03 WebP photo');
  const webp = fs.readFileSync(process.env.WEBP_FILE);
  const n = Date.now().toString().slice(-8);
  const data = { clientRequestId: L.randomUUID(), fullName: 'Web P', phone: `+9197${n}`, email: `webp.${stamp}@example.org`, position: 'QA',
    interviewerId: priyaId, roomId: rooms[1].id, allottedMinutes: 30, noticeAcknowledged: true, confirmRoomConflict: true };
  const fd = new FormData();
  fd.append('data', new Blob([JSON.stringify(data)], { type: 'application/json' }));
  fd.append('photo', new Blob([webp], { type: 'image/webp' }), 'p.webp');
  r = await guard.req('POST', '/api/guard/check-ins', { form: fd });
  check('WebP check-in accepted (201)', r.status === 201, JSON.stringify(r.data).slice(0, 200));
  if (r.status === 201) {
    const photo = await guard.req('GET', r.data.photoUrl, { raw: true });
    const bytes = Buffer.from(await photo.arrayBuffer());
    check('stored photo is a JPEG', bytes[0] === 0xff && bytes[1] === 0xd8, photo.headers.get('content-type'));
    await guard.post(`/api/interviews/${r.data.id}/exit`, {});
  }
}

console.log('\n== 06 email log');
r = await admin.get('/api/admin/emails?type=USER_INVITE&size=5');
check('email log lists invites', r.status === 200 && r.data.items.length > 0 && r.data.items.every((e) => e.type === 'USER_INVITE'));
const emailId = r.data.items[0].id;
r = await admin.get(`/api/admin/emails/${emailId}`);
check('detail has body text + attempt log', r.status === 200 && typeof r.data.bodyText === 'string' && Array.isArray(r.data.attemptLog), JSON.stringify(Object.keys(r.data)));
r = await admin.get('/api/admin/emails/stats');
check('stats has all five statuses', ['PENDING', 'SENDING', 'SENT', 'FAILED', 'SUPERSEDED'].every((k) => k in r.data));
const sentBefore = (await L.mails()).length;
r = await admin.post(`/api/admin/emails/${emailId}/resend`);
check('resend 200 returns a new id', r.status === 200 && r.data.id && r.data.id !== emailId);
check('resent copy gets delivered', !!(await waitFor(async () => (await L.mails()).length > sentBefore, { timeout: 15000 })));
r = await guard.get('/api/admin/emails');
check('guard cannot read the email log (403)', r.status === 403);

console.log('\n== 10 audit log');
r = await admin.get(`/api/admin/audit?action=USER_CREATED,INVITE_SENT&size=10`);
check('audit search by actions', r.status === 200 && r.data.items.length > 0 && r.data.items.every((a) => ['USER_CREATED', 'INVITE_SENT'].includes(a.action)), JSON.stringify(r.data).slice(0, 200));
r = await admin.get(`/api/admin/audit?ref=${encodeURIComponent(ci.data?.ref ?? 'IV')}&size=50`);
check('audit search by interview ref shows CHECKED_IN and EXITED', r.status === 200 && ['CHECKED_IN', 'EXITED'].every((a) => r.data.items.some((x) => x.action === a)));
const csv = await admin.req('GET', '/api/admin/audit/export?action=LOGIN_FAILED', { raw: true });
const bytes = Buffer.from(await csv.arrayBuffer()); // fetch().text() would strip the BOM
const text = bytes.toString('utf8').replace(/^\uFEFF/, '');
check('CSV export has BOM + header + attachment name', csv.status === 200 && bytes[0] === 0xef && bytes[1] === 0xbb && bytes[2] === 0xbf && text.startsWith('occurred_at') && /audit-log\.csv/.test(csv.headers.get('content-disposition') ?? ''));
r = await priya.get('/api/admin/audit');
check('interviewer cannot read the audit log (403)', r.status === 403);

process.exit(L.failureCount() ? 1 : 0);
