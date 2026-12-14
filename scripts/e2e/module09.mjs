// E2E for Module 09 (reports + export) against the real stack. Start the backend with a SMALL heap to prove the export streams:
//   APP_BOOTSTRAP_SEED_DEMO=true java -Xmx192m -jar backend/target/visitor-tracker.jar
// Needs docker (psql inside the compose postgres container) for the 50 000-row seed; that data is deleted again at the end.
// Leaves candidates named "E2E09 ..." and their interviews behind (like the other e2e scripts).
import { execFileSync } from 'node:child_process';
import * as L from './lib.mjs';
const { check } = L;

const PG = process.env.E2E_PG_CONTAINER || 'interview-visitor-tracking-system-postgres-1';
const psql = (sql) => execFileSync('docker', ['exec', '-i', PG, 'psql', '-U', 'visitor', '-d', 'visitor_tracker', '-v', 'ON_ERROR_STOP=1', '-t', '-A', '-c', sql]).toString().trim();

const env = await L.setup();
const { admin, guard, priya, interviewers, rooms } = env;
const stamp = Date.now().toString(36);
const anon = new L.Client();
// "today" is the COMPANY day (the server's reports use the company zone), not the UTC date of this machine
const tz = (await admin.get('/api/settings/public')).data.companyTimezone;
const today = new Intl.DateTimeFormat('en-CA', { timeZone: tz, year: 'numeric', month: '2-digit', day: '2-digit' }).format(new Date());
const roomA = rooms[0];

const download = async (qs) => {
  const res = await admin.req('GET', `/api/admin/exports/interviews?${new URLSearchParams(qs)}`, { raw: true });
  return { res, bytes: Buffer.from(await res.arrayBuffer()) };
};
const parseCsv = (text) => {
  const rows = []; let row = [], cell = '', q = false;
  for (let i = 0; i < text.length; i++) {
    const c = text[i];
    if (q) { if (c === '"') { if (text[i + 1] === '"') { cell += '"'; i++; } else q = false; } else cell += c; }
    else if (c === '"') q = true;
    else if (c === ',') { row.push(cell); cell = ''; }
    else if (c === '\n') { row.push(cell.replace(/\r$/, '')); rows.push(row); row = []; cell = ''; }
    else cell += c;
  }
  if (cell || row.length) { row.push(cell); rows.push(row); }
  return rows;
};

console.log('\n== role wall');
for (const path of ['summary', 'by-interviewer', 'by-room', 'by-position', 'by-day', 'response-times'].map((p) => `/api/admin/reports/${p}?from=${today}&to=${today}`).concat(`/api/admin/exports/interviews?from=${today}&to=${today}`)) {
  check(`guard 403 on ${path.split('?')[0]}`, (await guard.get(path)).status === 403);
  check(`interviewer 403 on ${path.split('?')[0]}`, (await priya.get(path)).status === 403);
  check(`anonymous 401 on ${path.split('?')[0]}`, (await anon.get(path)).status === 401);
}

console.log('\n== real check-ins show up in the reports');
const f = { from: today, to: today };
const before = (await admin.get(`/api/admin/reports/summary?${new URLSearchParams(f)}`)).data;
check('summary 200 with company-zone range and 24 peak hours', before?.range?.from === today && before.peakHours?.length === 24 && typeof before.range.timeZone === 'string', JSON.stringify(before?.range));
const names = [`=HYPERLINK("http://evil.test","E2E09 click ${stamp}")`, `E2E09 Zoë Müller ${stamp}`, `E2E09 Plain ${stamp}`];
const made = [];
for (const name of names) { const r = await L.checkIn(guard, { name, interviewerId: env.priyaId, roomId: roomA.id, minutes: 30 }); check(`check-in ${name.slice(0, 12)} 201`, r.status === 201, JSON.stringify(r.data)); made.push(r.data); }
const exited = await guard.post(`/api/interviews/${made[2].id}/exit`, {});
check('one interview exited normally', exited.status === 200, JSON.stringify(exited.data));
const after = (await admin.get(`/api/admin/reports/summary?${new URLSearchParams(f)}`)).data;
check('interviews +3', after.stats.interviews === before.stats.interviews + 3, `${before.stats.interviews} -> ${after.stats.interviews}`);
check('normalExits +1 and an average duration exists', after.stats.normalExits === before.stats.normalExits + 1 && typeof after.stats.avgDurationSeconds === 'number');
const byI = (await admin.get(`/api/admin/reports/by-interviewer?${new URLSearchParams(f)}`)).data;
check('by-interviewer lists Priya with at least 3', (byI.rows.find((r) => r.id === env.priyaId)?.stats.interviews ?? 0) >= 3);
check('by-room lists the room', ((await admin.get(`/api/admin/reports/by-room?${new URLSearchParams(f)}`)).data.rows.find((r) => r.id === roomA.id)?.stats.interviews ?? 0) >= 3);
const day = (await admin.get(`/api/admin/reports/by-day?${new URLSearchParams(f)}`)).data;
check('by-day has exactly one point for a one-day range', day.points.length === 1 && day.points[0].date === today);
check('response-times answers', (await admin.get(`/api/admin/reports/response-times?${new URLSearchParams(f)}`)).status === 200);
const narrow = (await admin.get(`/api/admin/reports/summary?${new URLSearchParams({ ...f, position: 'no-such-position-' + stamp })}`)).data;
check('a filter that matches nothing gives zero interviews and NO average (a dash, not 0 min)', narrow.stats.interviews === 0 && narrow.stats.avgDurationSeconds === undefined);

console.log('\n== validation');
for (const [qs, code] of [[{}, 'RANGE_REQUIRED'], [{ from: today, to: '2000-01-01' }, 'BAD_RANGE'], [{ from: '2024-01-01', to: '2025-06-01' }, 'RANGE_TOO_LONG']]) {
  const r = await admin.get(`/api/admin/reports/summary?${new URLSearchParams(qs)}`);
  check(`summary ${code}`, r.status === 400 && r.data.code === code, JSON.stringify(r.data));
}
check('export with a bad format 400 BAD_FORMAT', (await admin.get(`/api/admin/exports/interviews?${new URLSearchParams({ ...f, format: 'pdf' })}`)).data?.code === 'BAD_FORMAT');

console.log('\n== CSV export');
const auditBefore = (await admin.get('/api/admin/audit?action=EXPORT_CREATED&size=1')).data.total;
let { res, bytes } = await download({ ...f, position: 'Java Developer' });
check('200 text/csv attachment, no-store', res.status === 200 && /text\/csv/.test(res.headers.get('content-type')) && /attachment; filename="interviews_.*\.csv"/.test(res.headers.get('content-disposition')) && /no-store/.test(res.headers.get('cache-control')), `${res.status} ${res.headers.get('content-type')}`);
check('starts with the UTF-8 byte-order mark EF BB BF', bytes[0] === 0xef && bytes[1] === 0xbb && bytes[2] === 0xbf);
let text = bytes.toString('utf8').slice(1);
let rows = parseCsv(text);
const head = rows[0];
check('header has the specified columns', head[0] === 'Ref' && head.includes('Duration (min)') && head.includes('Exit type') && head.includes('Ack time (s)'), head.join('|'));
check('no phone / email columns by default and no @ addresses in the file', !head.includes('Phone') && !head.includes('Email') && !/@example\.org/.test(text));
check('accents arrive intact (Zoë Müller)', text.includes(`Zoë Müller ${stamp}`));
const evil = rows.find((r) => r[1]?.includes(`E2E09 click ${stamp}`));
check('=HYPERLINK(...) arrives as text with a leading quote', !!evil && evil[1].startsWith(`'=HYPERLINK(`), evil?.[1]);
const plain = rows.find((r) => r[1] === `E2E09 Plain ${stamp}`);
check('the exited interview has a duration and exit type NORMAL', !!plain && plain[head.indexOf('Duration (min)')] !== '' && plain[head.indexOf('Exit type')] === 'NORMAL', plain?.join('|'));
check('an interview still inside has no exit and no duration', rows.find((r) => r[1]?.includes(`Zoë Müller ${stamp}`))?.[head.indexOf('Duration (min)')] === '');
({ res, bytes } = await download({ ...f, includeContact: 'true' }));
text = bytes.toString('utf8').slice(1); rows = parseCsv(text);
check('includeContact=true adds Phone and Email columns with values', rows[0].includes('Phone') && rows[0].includes('Email') && /@example\.org/.test(text));
check('the ID number and photo are never exported', !/id.?proof|photo|passport|aadhaar/i.test(rows[0].join('|')));
const auditAfter = (await admin.get('/api/admin/audit?action=EXPORT_CREATED&size=5')).data;
check('two exports were audited (who, rows, includeContact)', auditAfter.total === auditBefore + 2 && /"includeContact": true/.test(auditAfter.items[0].details) && /"rows"/.test(auditAfter.items[0].details) && auditAfter.items[0].actor, JSON.stringify(auditAfter.items[0]));

console.log('\n== XLSX export');
({ res, bytes } = await download({ ...f, format: 'xlsx' }));
check('200 xlsx attachment', res.status === 200 && /spreadsheetml/.test(res.headers.get('content-type')) && /\.xlsx"/.test(res.headers.get('content-disposition')));
check('the body is a zip (PK) workbook', bytes[0] === 0x50 && bytes[1] === 0x4b && bytes.length > 2000, `${bytes.length} bytes`);

console.log('\n== the 50 000-row cap and streaming under a small heap');
const BULK = 'E2E09-BULK';
const lo = '2024-02-01', hi = '2024-02-29';
const cleanup = () => { psql(`DELETE FROM interviews WHERE position = '${BULK}'; DELETE FROM candidates WHERE full_name = '${BULK}';`); };
cleanup();
try {
  const seed = (n) => psql(`
    WITH c AS (INSERT INTO candidates (full_name) VALUES ('${BULK}') RETURNING id)
    INSERT INTO interviews (public_ref, client_request_id, candidate_id, position, interviewer_id, room_id, checked_in_by, status, allotted_minutes, max_extensions,
           extensions_used, deadline_at, checked_in_at, exited_at, exit_type, status_at_exit)
    SELECT 'E9B-' || g, gen_random_uuid(), c.id, '${BULK}', '${env.priyaId}', '${roomA.id}', (SELECT id FROM users WHERE email = 'guard@example.com'), 'EXITED', 60, 2, g % 3,
           t + interval '60 minutes', t, t + (20 + g % 40) * interval '1 minute', 'NORMAL', 'IN_INTERVIEW'
    FROM c, (SELECT g, timestamptz '${lo} 00:00+05:30' + (g % 28) * interval '1 day' + (g % 600) * interval '1 minute' AS t FROM generate_series(1, ${n}) g) s`);
  seed(50001);
  const q = { from: lo, to: hi, position: BULK };
  const sum = (await admin.get(`/api/admin/reports/summary?${new URLSearchParams(q)}`)).data;
  check('the report itself still works on 50 001 rows', sum.stats.interviews === 50001, JSON.stringify(sum.stats.interviews));
  const auditN = (await admin.get('/api/admin/audit?action=EXPORT_CREATED&size=1')).data.total;
  const refused = await admin.get(`/api/admin/exports/interviews?${new URLSearchParams(q)}`);
  check('50 001 rows: 413 EXPORT_TOO_LARGE with advice, before any byte', refused.status === 413 && refused.data.code === 'EXPORT_TOO_LARGE' && /Narrow/.test(refused.data.message), JSON.stringify(refused.data));
  check('a refused export is not audited', (await admin.get('/api/admin/audit?action=EXPORT_CREATED&size=1')).data.total === auditN);
  psql(`DELETE FROM interviews WHERE public_ref = 'E9B-1'`);
  for (const format of ['csv', 'xlsx']) {
    const t0 = Date.now();
    const d = await download({ ...q, format });
    const ms = Date.now() - t0;
    check(`${format}: exactly 50 000 rows exported under -Xmx192m in ${ms} ms`, d.res.status === 200 && d.res.headers.get('x-export-rows') === '50000' && d.bytes.length > 100000, `${d.res.status} ${d.bytes.length} bytes`);
    if (format === 'csv') check('csv: 50 001 lines (header + rows)', parseCsv(d.bytes.toString('utf8').slice(1)).filter((r) => r.length > 1).length === 50001);
  }
  const health = await fetch(`${L.BASE}/actuator/health`);
  check('the backend is still healthy afterwards', health.status === 200);
} finally {
  cleanup();
}
check('the bulk data is gone again', psql(`SELECT count(*) FROM interviews WHERE position = '${BULK}'`) === '0');

console.log(L.failureCount() === 0 ? '\nALL PASS' : `\n${L.failureCount()} FAILED`);
process.exit(L.failureCount() === 0 ? 0 : 1);
