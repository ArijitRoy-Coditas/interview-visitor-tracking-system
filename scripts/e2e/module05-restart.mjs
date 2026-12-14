// Module 05 acceptance criterion 4: kill the app (kill -9) in the middle of an alert, restart it later.
// Expected: exactly one alert, ONE catch-up reminder (no burst), and then the normal sequence; nothing duplicated.
// This script starts and kills its own backend: stop any other backend on :8080 first.
//   node scripts/e2e/module05-restart.mjs
import { spawn } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import * as L from './lib.mjs';
const { check, sleep, waitFor } = L;

const JAR = fileURLToPath(new URL('../../backend/target/visitor-tracker.jar', import.meta.url));
let proc = null;
const envVars = { ...process.env, APP_TIME_SCALE: '30', APP_RECONCILE_INTERVAL_MS: '3000', APP_RECONCILE_GRACE_MS: '1500', APP_BOOTSTRAP_SEED_DEMO: 'true', APP_PHOTO_DIR: '/tmp/e2e-restart-photos' };
async function start() {
  proc = spawn('java', ['-jar', JAR], { env: envVars, stdio: 'ignore' });
  const up = await waitFor(async () => { try { return (await fetch(L.BASE + '/actuator/health')).ok; } catch { return false; } }, { timeout: 60000, every: 300 });
  if (!up) throw new Error('backend did not start');
}
async function crash() { proc.kill('SIGKILL'); await new Promise((r) => proc.once('exit', r)); }
const classify = (ms) => ({
  initial: ms.filter((m) => m.subject.startsWith('[Action needed]')),
  reminders: ms.filter((m) => /^\[Reminder \d\/\d\]/.test(m.subject)),
  escalation: ms.filter((m) => m.subject.startsWith('[Escalation]')),
  exhausted: ms.filter((m) => m.subject.startsWith('[No response]')),
});
const nums = (c) => c.reminders.map((m) => m.subject.match(/Reminder (\d)/)[1]).sort().join(',');

try {
  await start();
  let env = await L.setup();
  await L.clearMail();

  console.log('\n== A  crash in the middle of the alert cycle (after reminder 1), 8 s of downtime (= 4 reminder intervals)');
  const NAME = 'Restart Alpha';
  let iv = (await L.checkIn(env.guard, { name: NAME, interviewerId: env.priyaId, roomId: env.rooms[0].id })).data;
  await waitFor(async () => (classify(await L.mailsAbout(NAME)).reminders.length >= 1 ? true : null), { timeout: 30000 });
  await crash();
  const crashedAt = Date.now();
  const beforeDown = classify(await L.mailsAbout(NAME));
  console.log('   emails before the crash: initial', beforeDown.initial.length, 'reminders', beforeDown.reminders.length);
  await sleep(8000);
  const during = classify(await L.mailsAbout(NAME));
  check('nothing is sent while the app is down', during.reminders.length === beforeDown.reminders.length);
  const restartAt = Date.now();
  await start();
  const full = await waitFor(async () => (classify(await L.mailsAbout(NAME)).exhausted.length ? true : null), { timeout: 40000 });
  check('cycle finishes (exhausted)', !!full);
  let c = classify(await L.mailsAbout(NAME));
  const afterRestart = c.reminders.filter((m) => m.created.getTime() >= restartAt).sort((x, y) => x.created - y.created);
  const gaps = afterRestart.map((m, i) => (i ? m.created - afterRestart[i - 1].created : null)).slice(1);
  check('exactly ONE catch-up reminder: later reminders are a full interval (2 s) apart, no burst', afterRestart.length >= 1 && gaps.every((g) => g > 1200), gaps.join(','));
  check('the catch-up reminder follows the last pre-crash one without repeating its number',
    new Set(c.reminders.map((m) => m.subject)).size === c.reminders.length);
  check('one initial email only', c.initial.length === 1, c.initial.length);
  check('reminders are exactly 1..5, each once (no duplicates, none skipped)', nums(c) === '1,2,3,4,5', nums(c));
  check('exactly one escalation and one exhausted notice', c.escalation.length === 1 && c.exhausted.length === 1);
  const al = (await (async () => { env = await L.setup(); return env.admin.get(`/api/interviews/${iv.id}/alerts`); })()).data;
  check('exactly one alert row for the cycle', al.length === 1 && al[0].exhaustedAt, JSON.stringify(al));
  await env.guard.post(`/api/interviews/${iv.id}/exit`, {});

  console.log('\n== B  crash BEFORE the deadline, restart AFTER it (3 intervals late)');
  await L.clearMail();
  const NAMEB = 'Restart Beta';
  iv = (await L.checkIn(env.guard, { name: NAMEB, interviewerId: env.priyaId, roomId: env.rooms[1].id })).data;
  await sleep(2000);
  await crash();
  const dl = new Date(iv.deadlineAt).getTime();
  await sleep(Math.max(0, dl + 6000 - Date.now()));
  check('no alert while down', classify(await L.mailsAbout(NAMEB)).initial.length === 0);
  await start();
  const first = await waitFor(async () => (classify(await L.mailsAbout(NAMEB)).initial.length ? true : null), { timeout: 15000 });
  check('after the restart the alert is opened immediately', !!first);
  env = await L.setup();
  const ivState = (await env.guard.get(`/api/interviews/${iv.id}`)).data;
  check('status OVERTIME', ivState.status === 'OVERTIME', ivState.status);
  const ex = await waitFor(async () => (classify(await L.mailsAbout(NAMEB)).exhausted.length ? true : null), { timeout: 40000 });
  c = classify(await L.mailsAbout(NAMEB));
  check('exactly one alert, reminders 1..5 once each, one escalation, one exhausted', !!ex && c.initial.length === 1 && nums(c) === '1,2,3,4,5' && c.escalation.length === 1 && c.exhausted.length === 1,
    `${c.initial.length} / ${nums(c)} / ${c.escalation.length} / ${c.exhausted.length}`);
  const tmo = (await env.admin.get('/api/admin/system/timers')).data;
  check('timer health after recovery: nothing overdue', tmo.overdue.deadlines === 0 && tmo.overdue.reminders === 0, JSON.stringify(tmo.overdue));
  await env.guard.post(`/api/interviews/${iv.id}/exit`, {});
} finally {
  if (proc && proc.exitCode === null) proc.kill('SIGKILL');
}
console.log(`\n${L.failureCount() === 0 ? 'ALL PASSED' : L.failureCount() + ' FAILED'}`);
process.exit(L.failureCount() ? 1 : 0);
