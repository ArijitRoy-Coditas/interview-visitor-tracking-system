// Module 05 e2e: timers, overtime alerts, acknowledgement. Needs the backend started with
//   APP_TIME_SCALE=30 APP_RECONCILE_INTERVAL_MS=3000 APP_RECONCILE_GRACE_MS=1500 APP_BOOTSTRAP_SEED_DEMO=true
// (1 "minute" = 2 s; a 5-minute interview is over after 10 s). Mailpit must be running.
import * as L from './lib.mjs';
const { check, sleep, waitFor } = L;

const env = await L.setup();
const { admin, guard, priya, priyaId, rooms } = env;
const room = rooms[0].id;
const tokenOf = async (m) => (await L.mailBody(m.id)).match(/\/ack\/([A-Za-z0-9_-]+)/)?.[1];
const classify = (ms) => ({
  initial: ms.filter((m) => m.subject.startsWith('[Action needed]')),
  reminders: ms.filter((m) => /^\[Reminder \d\/\d\]/.test(m.subject)),
  escalation: ms.filter((m) => m.subject.startsWith('[Escalation]')),
  exhausted: ms.filter((m) => m.subject.startsWith('[No response]')),
  other: ms.filter((m) => !/^\[(Action needed|Reminder|Escalation|No response)/.test(m.subject)),
});
const card = async (id) => (await guard.get(`/api/interviews/${id}`)).data;
const qrtz = async (needle) => { // pending Quartz triggers mentioning an id (via the admin timers endpoint is coarse; use counts)
  return (await admin.get('/api/admin/system/timers')).data;
};

console.log('\n== S1  unacknowledged cycle, silence never extends, exhausted can still be acknowledged (AC1, AC2, AC7)');
await L.clearMail();
const NAME1 = 'Scenario One';
let r = await L.checkIn(guard, { name: NAME1, interviewerId: priyaId, roomId: room });
check('check-in created (201)', r.status === 201, JSON.stringify(r.data));
const iv1 = r.data;
const deadline1 = new Date(iv1.deadlineAt).getTime();
check('guard may not extend before the deadline', (await guard.post(`/api/interviews/${iv1.id}/extend`, {})).status === 409);
const exhausted = await waitFor(async () => (classify(await L.mailsAbout(NAME1)).exhausted.length ? true : null), { timeout: 40000 });
check('alert cycle reaches EXHAUSTED', !!exhausted);
let c = classify(await L.mailsAbout(NAME1));
check('exactly one initial email', c.initial.length === 1, c.initial.length);
check('initial email arrives within 5 s of the deadline (AC1)', c.initial[0] && c.initial[0].created - deadline1 < 5000 && c.initial[0].created - deadline1 > -500,
  c.initial[0] && c.initial[0].created - deadline1);
const subs = c.reminders.map((m) => m.subject.match(/Reminder (\d)\//)[1]).sort();
check('reminders 1..5, each exactly once (AC2)', subs.join(',') === '1,2,3,4,5', subs.join(','));
check('exactly one escalation, to Admin with interviewer in CC', c.escalation.length === 1 && c.escalation[0].to.includes('admin@example.com') && c.escalation[0].cc.includes('priya@example.com'),
  JSON.stringify(c.escalation.map((m) => [m.to, m.cc])));
check('exactly one exhausted notice to Admin', c.exhausted.length === 1 && c.exhausted[0].to.includes('admin@example.com'));
const rem = c.reminders.sort((a, b) => a.created - b.created);
const gaps = rem.map((m, i) => (i ? m.created - rem[i - 1].created : m.created - c.initial[0].created));
check('reminders are ~1 interval (2 s) apart, no bursts, no big delays', gaps.every((g) => g > 1200 && g < 3800), gaps.join(','));
check('escalation is sent with reminder 3', Math.abs(c.escalation[0].created - rem[2].created) < 1500);
let k = await card(iv1.id);
check('status OVERTIME, alert exhausted, still cannot extend (silence never lets guard extend)', k.status === 'OVERTIME' && k.alert?.exhaustedAt && !k.canExtend, JSON.stringify(k.alert));
check('extend is rejected (409) while unacknowledged', (await guard.post(`/api/interviews/${iv1.id}/extend`, {})).status === 409);
const tok1 = await tokenOf(c.initial[0]);
check('acknowledge link found in the email', !!tok1);
let pv = await L.Client.prototype.get.call(new L.Client(), `/api/public/acks/${tok1}`);
check('link preview shows state OPEN, candidate and room', pv.status === 200 && pv.data.state === 'OPEN' && pv.data.candidateName === NAME1 && pv.data.room, JSON.stringify(pv.data));
await new L.Client().get(`/api/public/acks/${tok1}`); await new L.Client().get(`/api/public/acks/${tok1}`);
k = await card(iv1.id);
check('mail-scanner GETs do NOT acknowledge (AC7)', k.alert?.status === 'OPEN' && !k.canExtend);
const before = (await L.mails()).length;

console.log('\n== S1b acknowledge after exhaustion, extend x2, terminate (AC5)');
const pub = new L.Client();
let a = await pub.post(`/api/public/acks/${tok1}`, {});
check('POST acknowledges (exhausted alert can still be acknowledged)', a.status === 200 && a.data.result === 'ACKNOWLEDGED', JSON.stringify(a.data));
a = await pub.post(`/api/public/acks/${tok1}`, {});
check('second POST is idempotent', a.data.result === 'ALREADY_ACKNOWLEDGED', JSON.stringify(a.data));
k = await card(iv1.id);
check('guard can now extend', k.canExtend === true && k.alert.status === 'ACKNOWLEDGED' && k.alert.ackMethod === 'EMAIL_LINK');
let e = await guard.post(`/api/interviews/${iv1.id}/extend`, { expectedExtensionsUsed: 0 });
check('extend #1 ok (1/2)', e.status === 200 && e.data.status === 'EXTENDED' && e.data.extensionsUsed === 1, JSON.stringify(e.data).slice(0, 200));
e = await guard.post(`/api/interviews/${iv1.id}/extend`, { expectedExtensionsUsed: 0 });
check('double-click of the same extension is idempotent (still 1/2)', e.status === 200 && e.data.extensionsUsed === 1);
pv = await pub.get(`/api/public/acks/${tok1}`);
check('old cycle-0 link now reports OUTDATED', pv.data.state === 'OUTDATED', pv.data.state);
const ov2 = await waitFor(async () => { const x = await card(iv1.id); return x.status === 'OVERTIME' && x.currentCycleNo === 1 ? x : null; }, { timeout: 60000 });
check('cycle 1: second deadline opens a new alert (cycle 1)', !!ov2 && ov2.alert?.status === 'OPEN');
check('stale token cannot acknowledge cycle 1 (AC: old link during cycle 1)', (await pub.post(`/api/public/acks/${tok1}`, {})).data.result === 'OUTDATED');
const init2 = await waitFor(async () => { const m = classify(await L.mailsAbout(NAME1)).initial; return m.length === 2 ? m : null; }, { timeout: 10000 });
check('cycle 1 has its own initial email', !!init2);
const tok2 = init2 && (await tokenOf(init2.sort((x, y) => y.created - x.created)[0]));
check('cycle-1 link differs from cycle-0 link', tok2 && tok2 !== tok1);
// interviewer acknowledges from the dashboard this time
const dash = await priya.post(`/api/interviews/${iv1.id}/acknowledge`);
check('dashboard acknowledge by the interviewer', dash.status === 200 && dash.data.result === 'ACKNOWLEDGED', JSON.stringify(dash.data));
check('guard cannot acknowledge (403)', (await guard.post(`/api/interviews/${iv1.id}/acknowledge`)).status === 403);
e = await guard.post(`/api/interviews/${iv1.id}/extend`, { expectedExtensionsUsed: 1 });
check('extend #2 ok (2/2)', e.status === 200 && e.data.extensionsUsed === 2);
const term = await waitFor(async () => { const x = await card(iv1.id); return x.status === 'TERMINATED' ? x : null; }, { timeout: 60000 });
check('after the last extension the status becomes TERMINATED, no alert cycle (AC5)', !!term && term.canExtend === false);
await sleep(3000);
const all = await L.mailsAbout(NAME1);
c = classify(all);
const mustLeave = c.other;
check('exactly one "must leave" email to the interviewer and one FYI to Admin', mustLeave.length === 2 && mustLeave.some((m) => m.to.includes('priya@example.com')) && mustLeave.some((m) => m.to.includes('admin@example.com')),
  JSON.stringify(mustLeave.map((m) => [m.subject, m.to])));
check('no third alert cycle was opened', (await guard.get(`/api/interviews/${iv1.id}/alerts`)).data.length === 2);
check('terminate extend attempt rejected', (await guard.post(`/api/interviews/${iv1.id}/extend`, {})).status === 409);
const tl = (await admin.get(`/api/interviews/${iv1.id}/timeline`)).data.map((x) => x.action ?? x.label ?? JSON.stringify(x));
console.log('   timeline:', tl.length, 'entries');
const x1 = await guard.post(`/api/interviews/${iv1.id}/exit`, {});
check('guard marks exit -> EXITED', x1.status === 200 && x1.data.status === 'EXITED');
check('exit is idempotent', (await guard.post(`/api/interviews/${iv1.id}/exit`, {})).status === 200);
const mailsAfterExit = (await L.mailsAbout(NAME1)).length;
await sleep(3000);
check('no emails after exit', (await L.mailsAbout(NAME1)).length === mailsAfterExit);
check('exited candidate: old link says EXITED', (await pub.get(`/api/public/acks/${tok2}`)).data.state === 'EXITED');
check('guard can no longer open an exited interview (404)', (await guard.get(`/api/interviews/${iv1.id}`)).status === 404);

console.log('\n== S2  acknowledging stops further reminders (AC3)');
await L.clearMail();
const NAME2 = 'Scenario Two';
r = await L.checkIn(guard, { name: NAME2, interviewerId: priyaId, roomId: room });
const iv2 = r.data;
const rem1 = await waitFor(async () => (classify(await L.mailsAbout(NAME2)).reminders.length >= 1 ? true : null), { timeout: 30000 });
check('reached reminder 1', !!rem1);
const t2 = await tokenOf(classify(await L.mailsAbout(NAME2)).initial[0]);
const ackAt = Date.now();
check('acknowledge', (await new L.Client().post(`/api/public/acks/${t2}`, {})).data.result === 'ACKNOWLEDGED');
await sleep(500);
const countAtAck = classify(await L.mailsAbout(NAME2)).reminders.length;
await sleep(9000);
c = classify(await L.mailsAbout(NAME2));
check('no reminder/escalation/exhausted email after the acknowledgement', c.reminders.length === countAtAck && c.escalation.length === 0 && c.exhausted.length === 0,
  `${countAtAck} -> ${c.reminders.length}`);
check('guard alert shows acknowledged', (await card(iv2.id)).alert.status === 'ACKNOWLEDGED');

console.log('\n== S3  two candidates, one interviewer: "acknowledge all", admin on behalf, other-cycle rules');
await L.clearMail();
const NAME3A = 'Scenario ThreeA', NAME3B = 'Scenario ThreeB';
const ivA = (await L.checkIn(guard, { name: NAME3A, interviewerId: priyaId, roomId: rooms[1].id })).data;
const ivB = (await L.checkIn(guard, { name: NAME3B, interviewerId: priyaId, roomId: rooms[2].id })).data;
const both = await waitFor(async () => (classify(await L.mailsAbout('Scenario Three')).initial.length === 2 ? true : null), { timeout: 30000 });
check('two separate alerts, each with its own email (subject has name + room)', !!both);
const initA = classify(await L.mailsAbout(NAME3A)).initial[0];
const tA = await tokenOf(initA);
pv = await new L.Client().get(`/api/public/acks/${tA}`);
check('preview lists the other pending alert of the same interviewer', pv.data.others?.length >= 1 && pv.data.others.some((o) => o.candidateName === NAME3B), JSON.stringify(pv.data.others));
a = await new L.Client().post(`/api/public/acks/${tA}`, { all: true });
check('"acknowledge all" acknowledges both', a.data.result === 'ACKNOWLEDGED' && a.data.alsoAcknowledged >= 1, JSON.stringify(a.data));
check('both cards show acknowledged', (await card(ivA.id)).canExtend && (await card(ivB.id)).canExtend);
const aud = (await admin.get(`/api/interviews/${ivB.id}/alerts`)).data;
check('alert history exposes who/how (EMAIL_LINK)', aud[0].ackMethod === 'EMAIL_LINK');
// admin on behalf needs a note
const ivC = (await L.checkIn(guard, { name: 'Scenario ThreeC', interviewerId: priyaId, roomId: rooms[3].id })).data;
const alertC = await waitFor(async () => { const x = (await admin.get(`/api/interviews/${ivC.id}/alerts`)).data; return x[0] ?? null; }, { timeout: 30000 });
check('alert opened for candidate C', !!alertC);
check('admin acknowledge without a note is rejected (400)', (await admin.post(`/api/admin/alerts/${alertC.id}/acknowledge`, {})).status === 400);
check('guard cannot use the admin endpoint (403)', (await guard.post(`/api/admin/alerts/${alertC.id}/acknowledge`, { note: 'x' })).status === 403);
check('admin acknowledges on behalf with a note', (await admin.post(`/api/admin/alerts/${alertC.id}/acknowledge`, { note: 'Called the interviewer by phone' })).data.result === 'ACKNOWLEDGED');
check('history says ADMIN_ON_BEHALF', (await admin.get(`/api/interviews/${ivC.id}/alerts`)).data[0].ackMethod === 'ADMIN_ON_BEHALF');
check('another interviewer cannot see/acknowledge Priya\'s interview (404)', await (async () => { const rahul = new L.Client(); await rahul.login('rahul@example.com', 'Demo-Pass-12345'); return (await rahul.post(`/api/interviews/${ivC.id}/acknowledge`)).status === 404; })());
check('unknown token -> 404, no information', (await new L.Client().get('/api/public/acks/not-a-real-token')).status === 404);
for (const id of [ivA.id, ivB.id, ivC.id, iv2.id]) await guard.post(`/api/interviews/${id}/exit`, {});

console.log('\n== S4  exit while an alert is open closes it and stops reminders');
await L.clearMail();
const NAME4 = 'Scenario Four';
const iv4 = (await L.checkIn(guard, { name: NAME4, interviewerId: priyaId, roomId: room })).data;
await waitFor(async () => (classify(await L.mailsAbout(NAME4)).initial.length ? true : null), { timeout: 30000 });
const t4 = await tokenOf(classify(await L.mailsAbout(NAME4)).initial[0]);
await guard.post(`/api/interviews/${iv4.id}/exit`, {});
const n4 = (await L.mailsAbout(NAME4)).length;
await sleep(5000);
check('no emails after exit', (await L.mailsAbout(NAME4)).length === n4);
check('ack link after exit says EXITED, no state change', (await new L.Client().post(`/api/public/acks/${t4}`, {})).data.result === 'EXITED');

console.log('\n== timers endpoint');
const tm = (await admin.get('/api/admin/system/timers')).data;
check('timer health: scheduler RUNNING, nothing overdue', tm.scheduler === 'RUNNING' && tm.overdue.deadlines === 0 && tm.overdue.reminders === 0, JSON.stringify(tm));
check('guard cannot read timer health (403)', (await guard.get('/api/admin/system/timers')).status === 403);

console.log(`\n${L.failureCount() === 0 ? 'ALL PASSED' : L.failureCount() + ' FAILED'}`);
process.exit(L.failureCount() ? 1 : 0);
