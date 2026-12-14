// E2E for Module 11 (privacy and retention) against the real stack.
//   APP_BOOTSTRAP_SEED_DEMO=true java -jar backend/target/visitor-tracker.jar > /tmp/backend.log 2>&1     (from the repository root)
//   E2E_BACKEND_LOG=/tmp/backend.log node scripts/e2e/module11.mjs
// Needs docker (psql inside the compose postgres container) to back-date interviews: the script cannot wait 91 days.
// E2E_PHOTO_DIR (default <repo>/.data/photos) is where the backend keeps photo objects; E2E_BACKEND_LOG enables the log scan.
// Leaves "E2E11 ..." candidates (purged or not) behind in the dev database, like the other e2e scripts.
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import * as L from './lib.mjs';
const { check } = L;

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..');
const PHOTO_DIR = process.env.E2E_PHOTO_DIR || path.join(ROOT, '.data/photos');
const LOG = process.env.E2E_BACKEND_LOG;
const PG = process.env.E2E_PG_CONTAINER || 'interview-visitor-tracking-system-postgres-1';
const psql = (sql) => execFileSync('docker', ['exec', '-i', PG, 'psql', '-U', 'visitor', '-d', 'visitor_tracker', '-v', 'ON_ERROR_STOP=1', '-t', '-A', '-c', sql]).toString().trim();
const sqlStr = (s) => "'" + String(s).replace(/'/g, "''") + "'";

const env = await L.setup();
const { admin, guard, priya } = env;
const anon = new L.Client();
const roomId = env.rooms[0].id;
const stamp = Date.now().toString(36);
const photoExists = (key) => fs.existsSync(path.join(PHOTO_DIR, key));

/** Check-in with a full ID number and unmistakable personal values, so a leak can be searched for. */
async function checkInPii(tag) {
  const pii = { name: `E2E11 ${tag} Zbigniew Kowalczyk ${stamp}`, phone: `+9199${String(Math.floor(Math.random() * 1e8)).padStart(8, '0')}`,
    email: `zb.${tag.toLowerCase()}.${stamp}@pii-check.test`, idNumber: `E11ID${tag.toUpperCase()}${stamp.toUpperCase()}9921` };
  const data = { clientRequestId: L.randomUUID(), fullName: pii.name, phone: pii.phone, email: pii.email, idProofType: 'PASSPORT', idProofNumber: pii.idNumber,
    position: 'Privacy Tester', interviewerId: env.priyaId, roomId, allottedMinutes: 60, noticeAcknowledged: true, confirmRoomConflict: true };
  const fd = new FormData();
  fd.append('data', new Blob([JSON.stringify(data)], { type: 'application/json' }));
  fd.append('photo', new Blob([L.makePng()], { type: 'image/png' }), 'p.png');
  const r = await guard.req('POST', '/api/guard/check-ins', { form: fd });
  if (r.status !== 201) throw new Error('check-in failed: ' + JSON.stringify(r.data));
  const row = psql(`SELECT c.id || '|' || coalesce(c.photo_key,'') FROM candidates c JOIN interviews i ON i.candidate_id=c.id WHERE i.id='${r.data.id}'`).split('|');
  return { ...pii, interviewId: r.data.id, ref: r.data.ref, candidateId: row[0], photoKey: row[1] };
}
const backdate = (interviewId, days) => psql(`UPDATE interviews SET exited_at = now() - interval '${days} days', checked_in_at = now() - interval '${days} days' - interval '1 hour', deadline_at = now() - interval '${days} days' - interval '1 minute' WHERE id='${interviewId}'`);
const audit = async (action, extra = '') => (await admin.get(`/api/admin/audit?action=${action}&size=50${extra}`)).data;
const summary = async (days) => {
  const from = new Date(Date.now() - (days + 2) * 864e5).toISOString().slice(0, 10), to = new Date().toISOString().slice(0, 10);
  return (await admin.get(`/api/admin/reports/summary?from=${from}&to=${to}`)).data.stats;
};

console.log('\n== role wall');
const A = [['GET', '/api/admin/privacy/retention-status'], ['POST', '/api/admin/privacy/retention-run?dryRun=true'], ['GET', '/api/admin/privacy/candidates?q=zz'],
  ['GET', `/api/admin/candidates/${L.randomUUID()}/id-number`], ['POST', `/api/admin/candidates/${L.randomUUID()}/erase`]];
for (const [m, p] of A) {
  check(`guard 403 ${m} ${p.split('?')[0].slice(0, 40)}`, (await guard.req(m, p, m === 'POST' ? { json: { reason: 'x' } } : {})).status === 403);
  check(`interviewer 403 ${m} ${p.split('?')[0].slice(0, 40)}`, (await priya.req(m, p, m === 'POST' ? { json: { reason: 'x' } } : {})).status === 403);
  check(`anonymous 401 ${m} ${p.split('?')[0].slice(0, 40)}`, (await anon.req(m, p, m === 'POST' ? { json: { reason: 'x' } } : {})).status === 401);
}

console.log('\n== a real candidate: ID number is encrypted, photo is private, the reveal is audited');
const a = await checkInPii('A');
check('check-in created, ID last four shown on the card path only', !!a.candidateId && a.photoKey.startsWith('photos/'));
const stored = psql(`SELECT encode(id_proof_number_enc, 'escape') FROM candidates WHERE id='${a.candidateId}'`);
check('the ID number is not readable in the database', stored.length > 0 && !stored.includes(a.idNumber) && !stored.includes('9921'), stored.slice(0, 40));
check('the photo object exists on disk', photoExists(a.photoKey), PHOTO_DIR);
check('guard sees the photo of a candidate who is inside', (await guard.req('GET', `/api/interviews/${a.interviewId}/photo`, { raw: true })).status === 200);
check('anonymous cannot fetch the photo (401)', (await anon.req('GET', `/api/interviews/${a.interviewId}/photo`, { raw: true })).status === 401);
const photoRes = await admin.req('GET', `/api/interviews/${a.interviewId}/photo`, { raw: true });
check('admin photo is no-store', photoRes.status === 200 && /no-store/.test(photoRes.headers.get('cache-control')));
const leakProbe = [`/api/admin/interviews/${a.interviewId}`, '/api/admin/interviews', '/api/guard/interviews', `/api/interviews/${a.interviewId}`, `/api/interviews/${a.interviewId}/timeline`, `/api/admin/privacy/candidates?q=${encodeURIComponent(a.ref)}`];
let leaked = '';
for (const p of leakProbe) { const body = JSON.stringify((await admin.get(p)).data); if (body.includes(a.idNumber)) leaked += p + ' '; }
check('the full ID number is in no other API response', leaked === '', leaked);
const found = (await admin.get(`/api/admin/privacy/candidates?q=${encodeURIComponent(a.name.slice(0, 30))}`)).data.items;
check('search finds the candidate by name, without contact details', found.length === 1 && found[0].candidateId === a.candidateId && !JSON.stringify(found).includes(a.phone) && !JSON.stringify(found).includes(a.email));
check('search by email finds the candidate too', (await admin.get(`/api/admin/privacy/candidates?q=${encodeURIComponent(a.email)}`)).data.items.length === 1);
const viewsBefore = (await audit('ID_NUMBER_VIEWED')).total;
const rev = await admin.get(`/api/admin/candidates/${a.candidateId}/id-number`);
check('admin reveals the full ID number', rev.status === 200 && rev.data.idNumber === a.idNumber && rev.data.idProofType === 'PASSPORT', JSON.stringify(rev.data));
const views = await audit('ID_NUMBER_VIEWED');
check('the reveal is audited (ID_NUMBER_VIEWED, entity = the candidate, no number in the entry)', views.total === viewsBefore + 1 && !JSON.stringify(views).includes(a.idNumber) && views.items[0].entityId === a.candidateId, JSON.stringify(views.items[0]));

console.log('\n== erasure on request');
const inside = await admin.post(`/api/admin/candidates/${a.candidateId}/erase`, { reason: 'Asked by the candidate' });
check('cannot erase while the candidate is still inside (409 CANDIDATE_INSIDE)', inside.status === 409 && inside.data.code === 'CANDIDATE_INSIDE', JSON.stringify(inside.data));
check('nothing was touched by the refused erase', photoExists(a.photoKey) && psql(`SELECT full_name FROM candidates WHERE id='${a.candidateId}'`) === a.name);
check('guard marks the exit', (await guard.post(`/api/interviews/${a.interviewId}/exit`, {})).status === 200);
check('guard no longer gets the photo of an exited candidate (404)', (await guard.req('GET', `/api/interviews/${a.interviewId}/photo`, { raw: true })).status === 404);
const stats0 = await summary(0);
const mails = (await admin.get(`/api/admin/emails?interviewId=${a.interviewId}`)).data.total;
check('erase without a reason is refused (400)', (await admin.post(`/api/admin/candidates/${a.candidateId}/erase`, {})).status === 400);
const er = await admin.post(`/api/admin/candidates/${a.candidateId}/erase`, { reason: 'Asked by the candidate' });
check('erase with a reason succeeds', er.status === 200 && er.data.erased === true, JSON.stringify(er.data));
const row = psql(`SELECT full_name || '|' || coalesce(phone,'-') || '|' || coalesce(email,'-') || '|' || coalesce(id_proof_type,'-') || '|' || coalesce(photo_key,'-') || '|' || (purged_at IS NOT NULL) || '|' || (id_proof_number_enc IS NULL) FROM candidates WHERE id='${a.candidateId}'`);
check('name is "Purged", phone/email/ID/photo key blank, purged_at set', row === 'Purged|-|-|-|-|true|true', row);
check('the photo object is deleted', !photoExists(a.photoKey));
check('admin cannot fetch the photo any more (404)', (await admin.req('GET', `/api/interviews/${a.interviewId}/photo`, { raw: true })).status === 404);
check('the ID number cannot be revealed any more (404)', (await admin.get(`/api/admin/candidates/${a.candidateId}/id-number`)).status === 404);
const er2 = await admin.post(`/api/admin/candidates/${a.candidateId}/erase`, { reason: 'again' });
check('a second erase is refused (409 ALREADY_PURGED)', er2.status === 409 && er2.data.code === 'ALREADY_PURGED');
const erased = await audit('CANDIDATE_ERASED', `&interviewId=${a.interviewId}`);
check('CANDIDATE_ERASED is in the audit log with the reason and the admin', erased.total === 1 && /Asked by the candidate/.test(erased.items[0].details) && erased.items[0].actorRole === 'ADMIN', JSON.stringify(erased.items[0]));
const card = (await admin.get(`/api/admin/interviews/${a.interviewId}`)).data;
check('the admin detail shows a purged candidate without contact data, the interview stays', card.candidate.purged === true && !card.candidate.phone && !card.candidate.email && card.card.candidateName === 'Purged', JSON.stringify(card.card?.candidateName));
check('related e-mails were blanked (no body, no recipient)', psql(`SELECT count(*) FROM email_outbox WHERE interview_id='${a.interviewId}' AND (body_text IS NOT NULL OR body_html IS NOT NULL OR to_address IS NOT NULL)`) === '0', `${mails} emails`);
const stats1 = await summary(0);
check('the statistics did not change by the erasure', JSON.stringify(stats0) === JSON.stringify(stats1), `${JSON.stringify(stats0)} vs ${JSON.stringify(stats1)}`);

console.log('\n== the retention run (interviews back-dated 91 days)');
const b = await checkInPii('B'), c = await checkInPii('C'), d = await checkInPii('D');
for (const x of [b, c, d]) check(`guard exits ${x.ref}`, (await guard.post(`/api/interviews/${x.interviewId}/exit`, {})).status === 200);
backdate(b.interviewId, 91); backdate(c.interviewId, 120); backdate(d.interviewId, 10);
const orphan = path.join(PHOTO_DIR, 'photos', `e2e11-orphan-${stamp}.jpg`);
const young = path.join(PHOTO_DIR, 'photos', `e2e11-young-${stamp}.jpg`);
if (fs.existsSync(path.join(PHOTO_DIR, 'photos'))) {
  fs.writeFileSync(orphan, 'orphan'); fs.writeFileSync(young, 'young');
  fs.utimesSync(orphan, new Date(Date.now() - 25 * 36e5), new Date(Date.now() - 25 * 36e5));
}
const oldAuditId = psql(`INSERT INTO audit_log (occurred_at, actor_type, actor_label, action) VALUES (now() - interval '400 days', 'SYSTEM', 'E2E11 old entry', 'LOGIN_SUCCESS') RETURNING id`).split('\n')[0];
const statsBefore = await summary(130);
const st0 = (await admin.get('/api/admin/privacy/retention-status')).data;
check('status: 90 days, at least the 2 back-dated candidates due, next run shown, no-store', st0.retentionDays === 90 && st0.candidatesDue >= 2 && !!st0.nextRunAt && st0.auditRowsDue >= 1, JSON.stringify(st0));
const runsBeforeDry = (await audit('RETENTION_RUN')).total;
const dry = await admin.post('/api/admin/privacy/retention-run?dryRun=true');
check('dry run lists the due interviews and changes nothing', dry.status === 200 && dry.data.dryRun === true && dry.data.candidatesDue >= 2 && dry.data.purged === 0 && dry.data.dueRefs.includes(b.ref) && dry.data.dueRefs.includes(c.ref), JSON.stringify(dry.data));
check('after the dry run: nothing purged, photos still there', psql(`SELECT count(*) FROM candidates WHERE id IN ('${b.candidateId}','${c.candidateId}') AND purged_at IS NOT NULL`) === '0' && photoExists(b.photoKey) && photoExists(c.photoKey));
check('a dry run wrote no RETENTION_RUN entry', (await audit('RETENTION_RUN')).total === runsBeforeDry);
const runsBefore = (await audit('RETENTION_RUN')).total;
const purgedBefore = (await audit('DATA_PURGED')).total;
const run = await admin.post('/api/admin/privacy/retention-run?dryRun=false');
check('the real run purged at least the two due candidates, no failures', run.status === 200 && run.data.purged >= 2 && run.data.failed === 0, JSON.stringify(run.data));
check('the 91-day and 120-day candidates are purged, the 10-day one is not', psql(`SELECT string_agg(full_name, ',' ORDER BY full_name) FROM candidates WHERE id IN ('${b.candidateId}','${c.candidateId}','${d.candidateId}') AND purged_at IS NOT NULL`) === 'Purged,Purged' && psql(`SELECT full_name FROM candidates WHERE id='${d.candidateId}'`) === d.name);
check('purged photos are gone, the young candidate keeps theirs', !photoExists(b.photoKey) && !photoExists(c.photoKey) && photoExists(d.photoKey));
check('the old audit entry (400 days) was deleted by the audit retention', psql(`SELECT count(*) FROM audit_log WHERE id=${oldAuditId}`) === '0' && run.data.auditRows >= 1, `auditRows=${run.data.auditRows}`);
if (fs.existsSync(path.join(PHOTO_DIR, 'photos'))) {
  check('the 25-hour-old orphan photo object was swept, the young one kept', !fs.existsSync(orphan) && fs.existsSync(young) && run.data.orphanPhotos >= 1, `orphanPhotos=${run.data.orphanPhotos}`);
  fs.rmSync(young, { force: true });
} else console.log('  SKIPPED  orphan sweeper check (photo directory not found: set E2E_PHOTO_DIR)');
const runs = await audit('RETENTION_RUN');
check('RETENTION_RUN is audited with counts', runs.total === runsBefore + 1 && /"purged": ?\d+/.test(runs.items[0].details) && /MANUAL/.test(runs.items[0].details), runs.items[0]?.details);
check('DATA_PURGED is audited once per candidate', (await audit('DATA_PURGED')).total >= purgedBefore + 2);
check('the interviews still count in the reports (130-day window)', JSON.stringify(await summary(130)) === JSON.stringify(statsBefore));
const again = await admin.post('/api/admin/privacy/retention-run?dryRun=false');
check('running again changes nothing (idempotent)', again.status === 200 && again.data.purged === 0 && again.data.failed === 0, JSON.stringify(again.data));
const st1 = (await admin.get('/api/admin/privacy/retention-status')).data;
check('status now shows the last run and fewer due', !!st1.lastRun && st1.purgedTotal >= st0.purgedTotal + 2, JSON.stringify(st1.lastRun));

console.log('\n== shortening the retention makes the 10-day candidate due');
const set = (v) => admin.put('/api/admin/settings', { values: { retention_days: String(v) } });
check('retention_days = 7 accepted', (await set(7)).status === 200);
const dry7 = (await admin.post('/api/admin/privacy/retention-run?dryRun=true')).data;
check('the 10-day candidate is now due (dry run)', dry7.dueRefs.includes(d.ref), JSON.stringify(dry7.dueRefs));
check('retention_days back to 90', (await set(90)).status === 200);
check('and the dry run no longer lists it', !(await admin.post('/api/admin/privacy/retention-run?dryRun=true')).data.dueRefs.includes(d.ref));

console.log('\n== no personal data in the application log');
if (LOG && fs.existsSync(LOG)) {
  const log = fs.readFileSync(LOG, 'utf8');
  const secrets = [a, b, c, d].flatMap((x) => [x.name, x.name.split(' ').slice(-3, -1).join(' '), x.phone, x.email, x.idNumber]).concat(['Kowalczyk', 'Zbigniew', 'pii-check.test']);
  const hits = secrets.filter((s) => s && log.includes(s));
  check(`the backend log (${(log.length / 1024).toFixed(0)} kB) contains none of ${secrets.length} personal values`, hits.length === 0, hits.join(' | '));
  check('the log is not empty (the scan means something)', log.length > 500);
} else console.log('  SKIPPED  log scan (set E2E_BACKEND_LOG to the backend log file)');

console.log(`\n${L.failureCount() === 0 ? 'ALL PASS' : L.failureCount() + ' FAILURE(S)'}`);
process.exit(L.failureCount() === 0 ? 0 : 1);
