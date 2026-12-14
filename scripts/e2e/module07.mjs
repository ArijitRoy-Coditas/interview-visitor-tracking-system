// Module 07 e2e: live updates over SSE. (email.failed audience is covered by unit tests, not here.) Needs the backend started with
//   APP_TIME_SCALE=30 APP_RECONCILE_INTERVAL_MS=3000 APP_RECONCILE_GRACE_MS=1500 APP_BOOTSTRAP_SEED_DEMO=true
import * as L from './lib.mjs';
const { check, sleep, waitFor } = L;

const env = await L.setup();
const { admin, guard, priya, priyaId, rooms } = env;
const rahul = env.interviewers.find((i) => /rahul/i.test(i.name));
const rahulC = new L.Client(); await rahulC.login('rahul@example.com', 'Demo-Pass-12345');
const room = (n) => rooms[n % rooms.length].id;

console.log('\n== S0  transport');
const anon = await L.openStream(new L.Client());
check('stream needs a login (401)', anon.status === 401, String(anon.status));
const g = await L.openStream(guard);
check('200 text/event-stream', g.status === 200 && /text\/event-stream/.test(g.headers.get('content-type')), g.headers.get('content-type'));
check('X-Accel-Buffering: no', g.headers.get('x-accel-buffering') === 'no');
check('first bytes arrive at once (open comment)', await waitFor(() => g.pings >= 1, { timeout: 2000, every: 50 }));

console.log('\n== S1  check-in reaches Guard, Admin and the assigned Interviewer within 1 s, nobody else (AC1, AC2)');
const adm = await L.openStream(admin), p = await L.openStream(priya), r = await L.openStream(rahulC);
await sleep(300);
const t0 = Date.now();
const ci = await L.checkIn(guard, { name: 'Live One', interviewerId: priyaId, roomId: room(0), minutes: 30 });
check('check-in 201', ci.status === 201, JSON.stringify(ci.data).slice(0, 150));
const iv = ci.data;
const matches = (d) => d?.id === iv.id;
const eg = await g.waitFor('interview.created', matches, 1000), ea = await adm.waitFor('interview.created', matches, 1000), ep = await p.waitFor('interview.created', matches, 1000);
check('guard got interview.created < 1 s', !!eg, eg && `${eg.at - t0} ms`);
check('admin got interview.created < 1 s', !!ea);
check('assigned interviewer (Priya) got it < 1 s', !!ep);
await sleep(1500);
check("other interviewer (Rahul) got NOTHING about Priya's candidate", r.events.filter((e) => e.type !== 'resync').length === 0, JSON.stringify(r.events.map((e) => e.type)));
const raw = JSON.stringify(eg?.data ?? {});
check('payload has no phone / email / ID number', !/phone|email|idNumber|@example/i.test(raw), raw.slice(0, 200));
check('payload carries serverNow and the card fields', !!eg?.data.serverNow && eg.data.candidateName === 'Live One' && eg.data.photoUrl?.includes(iv.id));
const ids = g.events.map((e) => Number(e.id));
check('ids are increasing numbers', ids.every((x, i) => i === 0 || x > ids[i - 1]), ids.join(','));

console.log('\n== S2  start -> interview.updated (coalesced), exit -> interview.exited');
await priya.post(`/api/interviews/${iv.id}/start`, {});
const upd = await g.waitFor('interview.updated', (d) => d.id === iv.id && d.status === 'IN_INTERVIEW', 2000);
check('guard sees the interview turn IN_INTERVIEW', !!upd);
const ack0 = g.events.length;

console.log('\n== S3  reconnect with Last-Event-ID replays what was missed; wrong id => resync (AC3)');
const lastSeen = g.lastId;
g.abort();
await waitFor(() => g.ended, { timeout: 2000 });
const ci2 = await L.checkIn(guard, { name: 'Live Missed', interviewerId: priyaId, roomId: room(1), minutes: 30 });
const g2 = await L.openStream(guard, { lastEventId: lastSeen });
const miss = await g2.waitFor('interview.created', (d) => d.id === ci2.data.id, 2000);
check('missed check-in is replayed after reconnect', !!miss);
check('nothing already seen is replayed twice', !g2.events.some((e) => e.type === 'interview.created' && e.data.id === iv.id));
check('no resync needed when the gap is in the buffer', !g2.events.some((e) => e.type === 'resync'));
const g3 = await L.openStream(guard, { lastEventId: 5 });
const rs = await g3.waitFor('resync', () => true, 2000);
check('unknown / too-old id => resync', !!rs);
check('resync carries the current id so the next reconnect is clean', !!rs && Number(rs.id) >= Number(lastSeen));
g3.abort();
const rah2 = await L.openStream(rahulC, { lastEventId: ids[0] - 1 });
await sleep(800);
check("Rahul's replay contains none of Priya's candidates", !rah2.events.some((e) => e.type.startsWith('interview.') || e.type.startsWith('alert.')), JSON.stringify(rah2.events.map((e) => e.type)));
rah2.abort();

console.log('\n== S4  deadline passes: alert.opened, then (max_extensions=0) interview.terminated within 2 s (AC4)');
await admin.put('/api/admin/settings', { values: { max_extensions: '0' } });
const ci3 = await L.checkIn(guard, { name: 'Live Overtime', interviewerId: priyaId, roomId: room(2), minutes: 5 });
const deadline = new Date(ci3.data.deadlineAt).getTime();
const opened = await g2.waitFor('alert.opened', (d) => d.id === ci3.data.id, 15000);
const term = await g2.waitFor('interview.terminated', (d) => d.id === ci3.data.id, 15000);
check('guard got interview.terminated', !!term, JSON.stringify(g2.events.slice(-3).map((e) => e.type)));
check('terminated reached the guard < 2 s after its deadline', !!term && term.at - deadline < 2000, term && `${term.at - deadline} ms`);
check('payload status TERMINATED', term?.data.status === 'TERMINATED');
const pt = await p.waitFor('interview.terminated', (d) => d.id === ci3.data.id, 2000);
check('interviewer got it as well', !!pt);
check('admin got it as well', !!(await adm.waitFor('interview.terminated', (d) => d.id === ci3.data.id, 2000)));
await admin.put('/api/admin/settings', { values: { max_extensions: '2' } });
await guard.post(`/api/interviews/${ci3.data.id}/exit`, {});
check('interview.exited is streamed to the guard', !!(await g2.waitFor('interview.exited', (d) => d.id === ci3.data.id, 2000)));

console.log('\n== S5  alert + acknowledge events (max_extensions back to 2)');
const ci4 = await L.checkIn(guard, { name: 'Live Ack', interviewerId: priyaId, roomId: room(3), minutes: 5 });
const op4 = await p.waitFor('alert.opened', (d) => d.id === ci4.data.id, 15000);
check('interviewer got alert.opened', !!op4);
await priya.post(`/api/interviews/${ci4.data.id}/acknowledge`, {});
const ak = await g2.waitFor('alert.acknowledged', (d) => d.id === ci4.data.id, 3000);
check('guard sees alert.acknowledged (so Extend can be pressed)', !!ak && ak.data.canExtend === true, JSON.stringify(ak?.data.alert));
await guard.post(`/api/interviews/${ci4.data.id}/exit`, {});

console.log('\n== S6  max 5 streams per user (oldest closed)');
const many = [];
for (let i = 0; i < 6; i++) many.push(await L.openStream(rahulC));
await sleep(500);
check('6th stream closed the 1st', many[0].ended && !many[5].ended, many.map((m) => m.ended).join(','));
many.forEach((m) => m.abort());

console.log('\n== S7  closing a session closes the stream (logout), deactivating a user closes theirs (AC5)');
const tmp = new L.Client(); await tmp.login('rahul@example.com', 'Demo-Pass-12345');
const ts = await L.openStream(tmp);
await sleep(300);
await tmp.post('/api/auth/logout');
check('logout ends the stream', !!(await waitFor(() => ts.ended, { timeout: 3000, every: 100 })));
const rs2 = await L.openStream(rahulC);
await sleep(300);
check('Rahul stream open before deactivation', !rs2.ended);
await admin.post(`/api/admin/users/${rahul.id}/deactivate`);
check('deactivating Rahul ends his stream', !!(await waitFor(() => rs2.ended, { timeout: 3000, every: 100 })));
check('and he cannot reconnect (401)', (await L.openStream(rahulC)).status === 401);
await admin.post(`/api/admin/users/${rahul.id}/activate`);

console.log('\n== S8  heartbeat every 20 s');
const before = g2.pings;
await sleep(21000);
check('at least one heartbeat comment in 21 s', g2.pings > before, `${before} -> ${g2.pings}`);

[g, g2, adm, p, r].forEach((s) => s.abort());
await guard.post(`/api/interviews/${iv.id}/exit`, {}); await guard.post(`/api/interviews/${ci2.data.id}/exit`, {});
console.log(`\n${L.failureCount() === 0 ? 'ALL PASSED' : L.failureCount() + ' FAILED'}`);
process.exit(L.failureCount() ? 1 : 0);
