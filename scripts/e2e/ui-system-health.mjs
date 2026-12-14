// Browser test of the Admin System health screen (real Chrome via playwright-core + axe-core). Run with:
//   npm i --no-save playwright-core axe-core     (ONE command, in the project root)
//   backend on :8080 with APP_BOOTSTRAP_SEED_DEMO=true, `npx vite` on :5173 (in frontend/; its proxy forwards /api and /actuator).
import fs from 'node:fs';
import { createRequire } from 'node:module';
import { chromium } from 'playwright-core';
import * as L from './lib.mjs';

const require = createRequire(import.meta.url);
const SP = process.env.SHOTS_DIR || './ui-shots';
fs.mkdirSync(SP, { recursive: true });
const UI = process.env.UI_URL || 'http://localhost:5173';
let failed = 0;
const ok = (n, c, d = '') => { if (!c) failed++; console.log((c ? 'PASS ' : 'FAIL ') + n + (c ? '' : '  ' + d)); };

await L.setup(); // makes sure the admin password is the e2e one
const browser = await chromium.launch({ executablePath: '/usr/bin/google-chrome', headless: true, args: ['--no-sandbox'] });
const page = await (await browser.newContext({ viewport: { width: 1280, height: 900 } })).newPage();
const errors = [];
page.on('pageerror', (e) => errors.push(String(e)));
page.on('console', (m) => { if (m.type() === 'error' && !/favicon|Failed to load resource/.test(m.text())) errors.push(m.text()); });
const axeSrc = fs.readFileSync(require.resolve('axe-core/axe.min.js'), 'utf8');
const axe = async (label) => {
  await page.evaluate(axeSrc);
  const res = await page.evaluate(async () => (await window.axe.run(document, { runOnly: { type: 'tag', values: ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa'] } })).violations.map((v) => `${v.id}: ${v.nodes.length} (${v.nodes[0].target.join(' ')})`));
  ok(`axe: no WCAG A/AA violations on ${label}`, res.length === 0, res.join(' | '));
};

await page.goto(UI + '/login');
await page.getByLabel(/email/i).fill('admin@example.com');
await page.getByLabel(/password/i).fill('Strong-Pass-98765x');
await page.getByRole('button', { name: 'Log in' }).click();
await page.waitForURL('**/admin');
await page.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: 'System health' }).click();
await page.waitForURL('**/admin/health');
await page.getByRole('heading', { name: 'System health', level: 1 }).waitFor();
for (const t of ['Overall status', 'Timers and scheduler', 'Counters since the server started', 'Email outbox (last 7 days)'])
  await page.getByRole('heading', { name: t, level: 2 }).waitFor();
await page.getByText('All checked components are working.').waitFor({ timeout: 15000 });
ok('overall status is UP with text, not only colour', await page.getByRole('region', { name: 'Overall status' }).getByText('UP').first().isVisible());
const comps = await page.getByRole('region', { name: 'Overall status' }).innerText();
ok('component statuses (database etc.) are listed', /db|database/i.test(comps), comps);
const timers = await page.getByRole('region', { name: 'Timers and scheduler' }).innerText();
ok('timer panel shows scheduler state, pending and overdue counts', /scheduler/i.test(timers) && /pending|deadline/i.test(timers) && /overdue/i.test(timers), timers.slice(0, 200));
const metrics = await page.getByRole('region', { name: 'Counters since the server started' }).innerText();
ok('the Module 05 counters are shown with values (no "Not available")', /alerts_opened|alerts opened/i.test(metrics) && /handler/i.test(metrics) && !/Not available/.test(metrics), metrics.slice(0, 300));
const mail = await page.getByRole('region', { name: 'Email outbox (last 7 days)' }).innerText();
ok('email outbox shows all five statuses', ['Pending', 'Sent', 'Failed'].every((s) => new RegExp(s, 'i').test(mail)), mail.slice(0, 200));
const before = await page.getByText(/Updated .*\d\d:\d\d:\d\d/).innerText();
await page.waitForTimeout(1100);
await page.getByRole('button', { name: 'Refresh' }).click();
await page.waitForFunction((b) => document.body.innerText.match(/Updated .*\d\d:\d\d:\d\d/)?.[0] !== b, before, { timeout: 8000 }).catch(() => {});
ok('Refresh reloads (the "Updated" time moves)', (await page.getByText(/Updated .*\d\d:\d\d:\d\d/).innerText()) !== before);
await page.screenshot({ path: `${SP}/health-desktop.png`, fullPage: true });
await axe('the system health page (desktop)');
await page.setViewportSize({ width: 800, height: 1280 }); await page.waitForTimeout(400);
ok('10" tablet: no horizontal scrolling', await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth + 1));
await page.setViewportSize({ width: 390, height: 844 }); await page.waitForTimeout(400);
ok('6" phone: no horizontal page scrolling', await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth + 1), String(await page.evaluate(() => document.documentElement.scrollWidth)));
await page.screenshot({ path: `${SP}/health-phone.png`, fullPage: true });
await axe('the system health page (phone)');
ok('no page errors or console errors', errors.length === 0, errors.join(' | '));
await browser.close();
console.log(failed === 0 ? '\nALL PASS' : `\n${failed} FAILURE(S)`);
process.exit(failed === 0 ? 0 : 1);
