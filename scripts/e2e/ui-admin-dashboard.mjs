// Browser test of the Module 08 Admin dashboard (real Chrome via playwright-core). Run with:
//   npm i --no-save playwright-core            (once, in the project root)
//   backend on :8080 started with APP_TIME_SCALE=30 APP_RECONCILE_INTERVAL_MS=3000 APP_RECONCILE_GRACE_MS=1500 APP_BOOTSTRAP_SEED_DEMO=true
//   (a "5 minute" interview then runs out after 10 s; the minimum allotted time is 5 minutes),
//   `npx vite` on :5173 (in frontend/). Screenshots go to $SHOTS_DIR (default ./ui-shots).
// Login is rate limited (20 / 10 min / IP): restart the backend between repeated runs.
import fs from 'node:fs';
import { chromium } from 'playwright-core';
import * as L from './lib.mjs';

const SP = process.env.SHOTS_DIR || './ui-shots';
fs.mkdirSync(SP, { recursive: true });
const UI = process.env.UI_URL || 'http://localhost:5173';
let failed = 0;
const ok = (n, c, d = '') => { if (!c) failed++; console.log((c ? 'PASS ' : 'FAIL ') + n + (c ? '' : '  ' + d)); };

const env = await L.setup();
const { guard, admin } = env;
const stamp = Date.now().toString(36);
const rahul = env.interviewers.find((i) => /rahul/i.test(i.name));
const [roomA, roomB] = env.rooms;

// Data first: one candidate with the shortest slot (5 min = 10 s at time scale 30, goes overtime for real), one with a long slot.
// polls until the condition holds (the table reloads a moment after the URL changes)
const until = async (fn, timeout = 8000) => !!(await L.waitFor(async () => { try { return await fn(); } catch { return false; } }, { timeout, every: 100 }));
const mk = async (name, interviewerId, roomId, minutes) => (await L.checkIn(guard, { name, interviewerId, roomId, minutes })).data;
const quick = await mk(`UI08 Quick ${stamp}`, env.priyaId, roomA.id, 5);
const slow = await mk(`UI08 Slow ${stamp}`, rahul.id, roomB.id, 60);
ok('seed: two check-ins', !!quick?.id && !!slow?.id, JSON.stringify([quick, slow]).slice(0, 200));

const browser = await chromium.launch({ executablePath: '/usr/bin/google-chrome', headless: true, args: ['--no-sandbox'] });
const ctx = await browser.newContext({ viewport: { width: 1280, height: 800 } });
const page = await ctx.newPage();
const errors = [];
page.on('pageerror', (e) => errors.push(String(e)));
page.on('console', (m) => { if (m.type() === 'error' && !/favicon|Failed to load resource/.test(m.text())) errors.push(m.text()); });

await page.goto(UI + '/login');
await page.getByLabel(/email/i).fill('admin@example.com');
await page.getByLabel(/password/i).fill('Strong-Pass-98765x');
await page.getByRole('button', { name: 'Log in' }).click();
await page.waitForURL('**/admin');
await page.getByRole('heading', { name: 'Dashboard', level: 1 }).waitFor();
ok('admin lands on the Dashboard', true);

const figures = page.getByRole('list', { name: 'Key figures' });
await figures.waitFor();
const tile = async (label) => Number((await figures.getByRole('link', { name: new RegExp('^' + label) }).innerText()).match(/(\d+)\s*$/)[1]);
ok('six figure tiles are shown', (await figures.getByRole('link').count()) === 6);
const insideBefore = await tile('Inside now');

// ---- table + search + sort
const search = page.getByLabel('Search name or reference');
await search.fill(stamp);
await page.waitForURL(`**/admin?q=${stamp}`);
const table = page.getByRole('table', { name: 'Interviews' });
await table.waitFor();
const rowCount = async () => (await table.getByRole('row').count()) - 1;
ok('search by the stamp shows both candidates', await until(async () => (await rowCount()) === 2), String(await rowCount()));
ok('rows show interviewer, room and a live countdown', (await table.getByText('Priya', { exact: false }).count()) > 0 && (await table.getByRole('timer').count()) === 2);

await table.getByRole('columnheader', { name: 'Candidate' }).getByRole('button').click();
await page.waitForURL(/sort=candidate%2Casc|sort=candidate,asc/);
const names = async () => (await table.getByRole('button', { name: /Open details of/ }).allInnerTexts());
ok('sorted by candidate ascending (Quick before Slow)', await until(async () => { const j = (await names()).join('|'); return j.indexOf('Quick') >= 0 && j.indexOf('Quick') < j.indexOf('Slow'); }), (await names()).join('|'));
await table.getByRole('columnheader', { name: 'Candidate' }).getByRole('button').click();
await page.waitForURL(/sort=candidate%2Cdesc|sort=candidate,desc/);
ok('and descending (Slow before Quick)', await until(async () => { const j = (await names()).join('|'); return j.indexOf('Slow') >= 0 && j.indexOf('Slow') < j.indexOf('Quick'); }), (await names()).join('|'));
await page.screenshot({ path: SP + '/admin-dashboard.png' });

// ---- bookmarkable: reload keeps the filters
await page.reload();
await table.waitFor();
ok('the filtered, sorted view survives a reload (it lives in the URL)', (await search.inputValue()) === stamp && (await until(async () => (await rowCount()) === 2)));

// ---- live: a new check-in appears without a reload, and the figure moves
const live = await mk(`UI08 Live ${stamp}`, env.priyaId, roomB.id, 60);
const t0 = Date.now();
await page.getByRole('button', { name: /Open details of UI08 Live/ }).waitFor({ timeout: 8000 });
ok(`a check-in made elsewhere appears live (${Date.now() - t0} ms)`, await until(async () => (await rowCount()) === 3));
await page.waitForFunction(([b]) => { const a = [...document.querySelectorAll('ul[aria-label="Key figures"] a')].find((x) => x.textContent.startsWith('Inside now')); return Number(a.textContent.match(/(\d+)$/)[1]) === b + 1; }, [insideBefore], { timeout: 8000 });
ok('"Inside now" went up by one without a reload', true);

// ---- drawer
await page.getByRole('button', { name: /Open details of UI08 Slow/ }).click();
const drawer = page.getByRole('dialog', { name: `UI08 Slow ${stamp}` });
await drawer.waitFor();
await drawer.getByText('Timeline', { exact: true }).waitFor();
await drawer.getByText(/Checked in at the gate/).waitFor();
ok('drawer shows phone, email and the timeline; the id is in the URL', (await drawer.getByText('Phone').count()) === 1 && (await drawer.getByText('Email', { exact: true }).count()) === 1 && /[?&]iv=/.test(page.url()));
await page.waitForTimeout(600); // the drawer slides in
const box = await drawer.boundingBox();
ok(`the desktop drawer sits fully inside the window (right edge ${Math.round(box.x + box.width)} of 1280 px)`, Math.abs(box.x + box.width - 1280) <= 1 && box.width >= 400);
await page.screenshot({ path: SP + '/admin-drawer.png' });
await page.keyboard.press('Escape');
await drawer.waitFor({ state: 'detached' });
ok('Escape closes the drawer and removes it from the URL', !/[?&]iv=/.test(page.url()));

// ---- a real overtime: the row, the tile and the drawer action all update live
console.log('  ... waiting for the 5-minute interview to run out (10 s at time scale 30)');
const overtime = await L.waitFor(async () => (await admin.get(`/api/admin/interviews/${quick.id}`)).data?.card?.status === 'OVERTIME', { timeout: 60000, every: 1000 });
ok('the short interview went OVERTIME on the server', !!overtime);
const quickRow = table.getByRole('row').filter({ hasText: `UI08 Quick ${stamp}` });
await quickRow.getByText('OVERTIME').waitFor({ timeout: 10000 });
await quickRow.getByText('Waiting for acknowledgement').waitFor({ timeout: 10000 });
ok('the row turned OVERTIME and says it waits for acknowledgement, live', true);
ok('"In overtime" tile shows at least 1', (await tile('In overtime')) >= 1);

await quickRow.getByRole('button', { name: /Open details of/ }).click();
const qd = page.getByRole('dialog', { name: `UI08 Quick ${stamp}` });
await qd.getByRole('button', { name: 'Acknowledge on behalf' }).click();
const ackDlg = page.getByRole('dialog', { name: /Acknowledge on the interviewer/ });
ok('confirming is impossible without a reason', await ackDlg.getByRole('button', { name: 'Acknowledge' }).isDisabled());
await ackDlg.getByLabel(/Why are you acknowledging/).fill('UI08: interviewer phoned HR');
await ackDlg.getByRole('button', { name: 'Acknowledge' }).click();
await ackDlg.waitFor({ state: 'detached' });
// While the drawer is open the page behind it is aria-hidden, so role locators on the table cannot see it: check inside the drawer.
await qd.getByRole('button', { name: 'Acknowledge on behalf' }).waitFor({ state: 'detached', timeout: 10000 });
await qd.getByText(/acknowledged by Administrator \(admin on behalf\)/).waitFor({ timeout: 10000 });
ok('after acknowledging on behalf the drawer shows the acknowledgement and no longer offers the action (server confirmed, not optimistic)', true);
ok('the audit trail shows the acknowledgement by the admin', /ADMIN_ON_BEHALF|admin on behalf/i.test(JSON.stringify((await admin.get(`/api/admin/interviews/${quick.id}`)).data.alerts)));

// ---- force exit from the drawer, then Needs review
await qd.getByRole('button', { name: 'Force exit' }).click();
const forceDlg = page.getByRole('dialog', { name: 'Close this interview?' });
await forceDlg.getByLabel(/Why is it being closed/).fill('UI08: left without being marked');
await forceDlg.getByRole('button', { name: 'Force exit' }).click();
await forceDlg.waitFor({ state: 'detached' });
await qd.getByText('EXITED', { exact: true }).waitFor({ timeout: 10000 });
await qd.getByRole('button', { name: 'Force exit' }).waitFor({ state: 'detached', timeout: 10000 });
ok('the drawer shows EXITED and offers no more actions', true);
await page.waitForTimeout(400);
await page.screenshot({ path: SP + '/admin-after-force-exit.png' });
await page.keyboard.press('Escape');
await qd.waitFor({ state: 'detached' });
await quickRow.getByText('EXITED', { exact: true }).waitFor({ timeout: 10000 });
ok('the table row is EXITED and the "waiting for acknowledgement" flag is gone', (await quickRow.getByText('Waiting for acknowledgement').count()) === 0);
await page.getByRole('tab', { name: 'Needs review' }).click();
await page.getByRole('table', { name: 'Needs review' }).waitFor();
const review = page.getByRole('table', { name: 'Needs review' }).getByRole('row').filter({ hasText: `UI08 Quick ${stamp}` });
await review.getByText('Closed by an Admin').waitFor({ timeout: 8000 });
ok('Needs review lists it with the reason in words', true);
await page.screenshot({ path: SP + '/admin-needs-review.png' });

// ---- phone viewport: nothing overflows the page, the drawer fills the screen
await page.setViewportSize({ width: 390, height: 844 });
await page.getByRole('tab', { name: 'All interviews' }).click();
await table.waitFor();
const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
ok(`no horizontal page scroll at 390 px (overflow ${overflow}px; the table scrolls inside its own box)`, overflow <= 1);
await page.getByRole('button', { name: /Open details of UI08 Slow/ }).click();
const d2 = page.getByRole('dialog', { name: `UI08 Slow ${stamp}` });
await d2.waitFor();
await page.waitForTimeout(600);
const pb = await d2.boundingBox();
ok(`the drawer fills the phone screen (x=${Math.round(pb.x)}, width ${Math.round(pb.width)} px of 390)`, Math.abs(pb.x) <= 1 && pb.width >= 389 && pb.width <= 391);
const clipped = await d2.evaluate((el) => el.scrollWidth - el.clientWidth);
ok(`nothing inside the phone drawer is wider than the drawer (overflow ${clipped}px)`, clipped <= 1);
await page.screenshot({ path: SP + '/admin-phone-drawer.png' });

ok('no console errors or page errors', errors.length === 0, errors.join(' | ').slice(0, 400));
await browser.close();
console.log(failed === 0 ? '\nALL PASS' : `\n${failed} FAILED`);
process.exit(failed === 0 ? 0 : 1);
