// E2E for Module 08 (Admin dashboard read APIs) against the real stack. Needs the backend started with
//   APP_BOOTSTRAP_SEED_DEMO=true     (default time scale is fine; nothing here waits for a timer)
// Leaves demo data behind (candidates named "E2E08 ...") like the other e2e scripts.
import * as L from './lib.mjs';
const { check, waitFor } = L;

const env = await L.setup();
const { admin, guard, priya, interviewers, rooms } = env;
const stamp = Date.now().toString(36);
const rahul = interviewers.find((i) => /rahul/i.test(i.name));
const roomA = rooms[0], roomB = rooms[1];
const anon = new L.Client();

console.log('\n== role wall');
let first;
for (const path of ['/api/admin/dashboard', '/api/admin/interviews', '/api/admin/interviews/needs-review', '/api/admin/interviews/00000000-0000-0000-0000-000000000000']) {
  check(`guard 403 on ${path}`, (await guard.get(path)).status === 403);
  check(`interviewer 403 on ${path}`, (await priya.get(path)).status === 403);
  check(`anonymous 401 on ${path}`, (await anon.get(path)).status === 401);
}

console.log('\n== KPI tiles move with check-ins');
const k0 = (await admin.get('/api/admin/dashboard')).data;
check('KPI payload has all six counters + serverNow', ['insideNow', 'overtime', 'terminated', 'checkInsToday', 'emailsFailed', 'unacknowledgedAlerts'].every((k) => Number.isInteger(k0[k])) && !!k0.serverNow, JSON.stringify(k0));

const sse = await L.openStream(admin);
check('admin opens the live stream', sse.status === 200);

const nameA = `E2E08 Asha ${stamp}`, nameB = `E2E08 Bela ${stamp}`, nameC = `E2E08 100%_Chandra ${stamp}`;
let r = await L.checkIn(guard, { name: nameA, interviewerId: env.priyaId, roomId: roomA.id, minutes: 30 });
check('check-in A 201', r.status === 201, JSON.stringify(r.data));
const ivA = r.data;
r = await L.checkIn(guard, { name: nameB, interviewerId: rahul.id, roomId: roomB.id, minutes: 30 });
check('check-in B 201', r.status === 201, JSON.stringify(r.data));
const ivB = r.data;
r = await L.checkIn(guard, { name: nameC, interviewerId: env.priyaId, roomId: roomB.id, minutes: 30 });
check('check-in C 201', r.status === 201, JSON.stringify(r.data));
const ivC = r.data;

check('admin stream received interview.created for A', !!(await sse.waitFor('interview.created', (d) => d.id === ivA.id)));
const k1 = (await admin.get('/api/admin/dashboard')).data;
check('inside now +3', k1.insideNow === k0.insideNow + 3, `${k0.insideNow} -> ${k1.insideNow}`);
check('check-ins today +3', k1.checkInsToday === k0.checkInsToday + 3, `${k0.checkInsToday} -> ${k1.checkInsToday}`);
check('terminated / overtime unchanged', k1.terminated === k0.terminated && k1.overtime === k0.overtime);

console.log('\n== table: search, filters, sort, paging');
const list = async (qs) => (await admin.get(`/api/admin/interviews?${new URLSearchParams(qs)}`));
r = await list({ q: stamp });
check('search by the unique stamp finds exactly the 3 candidates', r.status === 200 && r.data.total === 3 && r.data.items.length === 3, JSON.stringify(r.data.total));
r = await list({ q: nameA.toLowerCase() });
check('search is case-insensitive and finds A', r.data.total === 1 && r.data.items[0].id === ivA.id);
r = await list({ q: ivB.ref });
check('search by reference finds B', r.data.total === 1 && r.data.items[0].id === ivB.id);
r = await list({ q: `100%_Chandra ${stamp}` });
check('a literal % and _ in the search text match only C', r.data.total === 1 && r.data.items[0].id === ivC.id);
r = await list({ q: '%' + stamp });
check('% is not a wildcard (nothing starts with "%<stamp>")', r.status === 200 && r.data.total === 0);
r = await list({ q: stamp, interviewerId: rahul.id });
check('filter by interviewer', r.data.total === 1 && r.data.items[0].id === ivB.id);
r = await list({ q: stamp, roomId: roomB.id });
check('filter by room', r.data.total === 2);
r = await list({ q: stamp, status: 'EXITED' });
check('filter by status EXITED -> none yet', r.data.total === 0);
r = await list({ q: stamp, status: 'checked_in, IN_INTERVIEW' });
check('status filter is tolerant of case and blanks', r.status === 200 && r.data.total === 3, JSON.stringify(r.data));
const today = new Date().toLocaleDateString('en-CA', { timeZone: 'Asia/Kolkata' }); // company zone default
r = await list({ q: stamp, from: today, to: today });
check('date range = today includes all three', r.data.total === 3, `today=${today} total=${r.data.total}`);
const tomorrow = new Date(Date.now() + 36 * 3600e3).toLocaleDateString('en-CA', { timeZone: 'Asia/Kolkata' });
r = await list({ q: stamp, from: tomorrow });
check('date range starting tomorrow excludes them', r.data.total === 0);
r = await list({ q: stamp, sort: 'candidate,asc' });
check('sort by candidate ascending', r.data.items.map((i) => i.candidateName).join('|') === [nameA, nameB, nameC].sort((a, b) => a.toLowerCase() < b.toLowerCase() ? -1 : 1).join('|'), r.data.items.map((i) => i.candidateName).join('|'));
r = await list({ q: stamp, sort: 'checkedInAt,desc' });
check('newest check-in first by default order', r.data.items[0].id === ivC.id && r.data.items[2].id === ivA.id);
r = await list({ q: stamp, size: 2, page: 1, sort: 'checkedInAt,asc' });
check('paging: page 2 of size 2 has 1 item, total 3', r.data.items.length === 1 && r.data.total === 3 && r.data.items[0].id === ivC.id);
r = await list({ status: 'FLYING' });
check('unknown status -> 400 BAD_STATUS', r.status === 400 && r.data.code === 'BAD_STATUS', JSON.stringify(r.data));
r = await list({ sort: 'password,asc' });
check('unknown sort column -> 400 BAD_SORT', r.status === 400 && r.data.code === 'BAD_SORT', JSON.stringify(r.data));
r = await list({ size: 100000 });
check('page size is capped at 100', r.status === 200 && r.data.size === 100);
const card = (await list({ q: nameA })).data.items[0];
check('table rows are full cards (photo, interviewer, room, status)', card.photoUrl === `/api/interviews/${ivA.id}/photo` && card.interviewerName && card.roomName === roomA.name && card.status);

console.log('\n== detail');
r = await admin.get(`/api/admin/interviews/${ivA.id}`);
check('detail 200 with card + candidate + histories', r.status === 200 && r.data.card.id === ivA.id && r.data.candidate && Array.isArray(r.data.extensions) && Array.isArray(r.data.alerts) && Array.isArray(r.data.emails), JSON.stringify(r.data).slice(0, 200));
check('detail carries phone and email', !!r.data.candidate.phone && !!r.data.candidate.email);
check('detail names who checked in', /guard/i.test(r.data.checkedInBy ?? ''), r.data.checkedInBy);
check('detail never carries a full ID number or ciphertext', !/idProofNumber|id_proof_number|Enc"/.test(JSON.stringify(r.data)));
const photo = await admin.req('GET', card.photoUrl, { raw: true });
check('admin can open the candidate photo', photo.status === 200 && /image\//.test(photo.headers.get('content-type') ?? ''), String(photo.status));
check('unknown interview -> 404', (await admin.get('/api/admin/interviews/00000000-0000-0000-0000-000000000000')).status === 404);
const tl = await admin.get(`/api/interviews/${ivA.id}/timeline`);
check('admin can read the timeline used by the drawer', tl.status === 200 && tl.data.some((e) => e.action === 'CHECKED_IN'));

console.log('\n== force exit -> KPI + needs review');
r = await admin.post(`/api/admin/interviews/${ivA.id}/force-exit`, { note: '' });
check('force exit without a note -> 400 NOTE_REQUIRED', r.status === 400 && r.data.code === 'NOTE_REQUIRED', JSON.stringify(r.data));
r = await admin.post(`/api/admin/interviews/${ivA.id}/force-exit`, { note: 'e2e08: left without being marked' });
check('force exit with a note 200 -> EXITED', r.status === 200 && r.data.status === 'EXITED', JSON.stringify(r.data));
check('admin stream received interview.exited', !!(await sse.waitFor('interview.exited', (d) => d.id === ivA.id)));
const k2 = (await admin.get('/api/admin/dashboard')).data;
check('inside now -1 after the force exit', k2.insideNow === k1.insideNow - 1, `${k1.insideNow} -> ${k2.insideNow}`);
r = await admin.get('/api/admin/interviews/needs-review?size=100');
const item = r.data.items?.find((i) => i.card.id === ivA.id);
check('needs-review lists the force-exited interview with reason ADMIN_FORCED', !!item && item.reasons.includes('ADMIN_FORCED'), JSON.stringify(item?.reasons));
check('needs-review does not list ordinary interviews (B is still inside)', !r.data.items.some((i) => i.card.id === ivB.id));
r = await admin.get(`/api/admin/interviews/${ivA.id}`);
check('detail now shows who closed it and the note', /admin/i.test(r.data.exitedBy ?? '') && /e2e08/.test(r.data.exitNote ?? ''), `${r.data.exitedBy} / ${r.data.exitNote}`);
r = await list({ q: stamp, status: 'EXITED' });
check('status EXITED now finds exactly A', r.data.total === 1 && r.data.items[0].id === ivA.id);
r = await admin.get('/api/admin/interviews/needs-review?days=0&size=1');
check('days is clamped to at least 1 (still 200)', r.status === 200);

console.log('\n== interviewer isolation still holds');
const mine = (await priya.get('/api/interviewer/interviews?scope=active')).data.items;
check('Priya sees her own candidates only', mine.some((c) => c.id === ivC.id) && !mine.some((c) => c.id === ivB.id));

sse.abort();
console.log(L.failureCount() === 0 ? '\nALL PASS' : `\n${L.failureCount()} FAILED`);
process.exit(L.failureCount() === 0 ? 0 : 1);
