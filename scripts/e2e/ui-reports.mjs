// Browser test of the Module 09 Reports page (real Chrome via playwright-core + axe-core). Run with:
//   npm i --no-save playwright-core axe-core     (ONE command, in the project root)
//   backend on :8080 with APP_BOOTSTRAP_SEED_DEMO=true, `npx vite` on :5173 (in frontend/). Screenshots go to $SHOTS_DIR (default ./ui-shots).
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

const env = await L.setup();
const stamp = Date.now().toString(36);
const tz = (await env.admin.get('/api/settings/public')).data.companyTimezone;
const today = new Intl.DateTimeFormat('en-CA', { timeZone: tz, year: 'numeric', month: '2-digit', day: '2-digit' }).format(new Date());
const quick = (await L.checkIn(env.guard, { name: `UI09 Quick ${stamp}`, interviewerId: env.priyaId, roomId: env.rooms[0].id, minutes: 30 })).data;
await env.guard.post(`/api/interviews/${quick.id}/exit`, {});
const evil = (await L.checkIn(env.guard, { name: `=SUM(1+1) UI09 ${stamp}`, interviewerId: env.priyaId, roomId: env.rooms[0].id, minutes: 30 })).data;
ok('seed: two check-ins, one exited', !!quick?.id && !!evil?.id);

const browser = await chromium.launch({ executablePath: '/usr/bin/google-chrome', headless: true, args: ['--no-sandbox'] });
const ctx = await browser.newContext({ viewport: { width: 1280, height: 900 }, acceptDownloads: true });
const page = await ctx.newPage();
const errors = [];
page.on('pageerror', (e) => errors.push(String(e)));
page.on('console', (m) => { if (m.type() === 'error' && !/favicon|Failed to load resource/.test(m.text())) errors.push(m.text()); });

await page.goto(UI + '/login');
await page.getByLabel(/email/i).fill('admin@example.com');
await page.getByLabel(/password/i).fill('Strong-Pass-98765x');
await page.getByRole('button', { name: 'Log in' }).click();
await page.waitForURL('**/admin');

console.log('\n== navigation and the default view');
await page.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: 'Reports' }).click();
await page.waitForURL('**/admin/reports');
await page.getByRole('heading', { name: 'Reports', level: 1 }).waitFor();
const summary = page.getByRole('list', { name: 'Summary' });
await summary.waitFor();
const scope = page.getByTestId('report-scope');
const scopeText = await scope.innerText();
ok('scope line shows the range, day count, company time zone and filters', /\(30 days\)/.test(scopeText) && scopeText.includes(`time zone ${tz}`) && /no other filters/.test(scopeText), scopeText);
ok('the default range ends today in the company zone', scopeText.includes(`to ${today}`) , scopeText);
ok('six summary tiles', (await summary.getByRole('listitem').count()) === 6);
ok('Interviews tile counts our two', Number((await summary.getByLabel(/^Interviews: /).innerText()).replace(/\D/g, '')) >= 2);
ok('the duration tile says how many exits were left out', /left out \(auto-closed, forced or back-dated\)/.test(await summary.innerText()));
ok('a definition opens when reached with the Tab key', await (async () => {
  await page.getByLabel('Position contains').focus();
  for (let i = 0; i < 4; i++) {
    await page.keyboard.press('Tab');
    if ((await page.evaluate(() => document.activeElement?.getAttribute('aria-label') ?? '')).startsWith('Definition of')) break;
  }
  const label = await page.evaluate(() => document.activeElement?.getAttribute('aria-label') ?? '');
  const shown = await page.getByRole('tooltip').first().waitFor({ timeout: 3000 }).then(() => true, () => false);
  return label.startsWith('Definition of') && shown;
})());
await page.getByRole('heading', { name: 'Interviews per day' }).waitFor();
ok('the line chart is an image with a text label', (await page.getByRole('img', { name: /Interviews and overtime per day/ }).count()) === 1);
ok('the hour chart and extension chart are present', (await page.getByRole('group', { name: 'Check-ins by hour of day' }).count()) === 1 && (await page.getByRole('list', { name: 'Interviews by number of extensions used' }).count()) === 1);
ok('the breakdown table lists Priya', await page.getByRole('table', { name: 'Interviews interviewer' }).getByText('Priya', { exact: false }).first().isVisible());
await page.screenshot({ path: `${SP}/reports-desktop.png`, fullPage: true });

console.log('\n== filters live in the URL');
await page.getByLabel('Position contains').fill('Java');
await page.waitForURL(/position=Java/);
ok('position filter is in the URL', page.url().includes('position=Java'));
await page.getByRole('tab', { name: 'By room' }).click();
await page.getByRole('table', { name: 'Interviews room' }).waitFor();
ok('By room tab shows the room table', page.url().includes('by=room'));
await page.getByLabel('To date').fill('2000-01-01');
await page.getByText('The "from" date must not be after the "to" date.').first().waitFor();
ok('a reversed range is explained and nothing is shown', /Fix the date range/.test(await scope.innerText()) && (await summary.count()) === 0);
ok('export is disabled while the range is invalid', await page.getByRole('button', { name: 'Download CSV' }).isDisabled());
await page.getByRole('button', { name: 'Reset to the last 30 days' }).click();
await summary.waitFor();
ok('reset returns to the default view', !page.url().includes('position='));

console.log('\n== downloads');
await page.getByLabel('Position contains').fill('Java');
await page.waitForURL(/position=Java/);
const readDownload = async (button) => {
  const [dl] = await Promise.all([page.waitForEvent('download'), page.getByRole('button', { name: button }).click()]);
  const p = `${SP}/${dl.suggestedFilename()}`;
  await dl.saveAs(p);
  return { name: dl.suggestedFilename(), bytes: fs.readFileSync(p) };
};
const csv = await readDownload('Download CSV');
ok('CSV file name carries the range', /^interviews_\d{4}-\d{2}-\d{2}_to_\d{4}-\d{2}-\d{2}\.csv$/.test(csv.name), csv.name);
ok('CSV starts with the BOM and has no contact details', csv.bytes[0] === 0xef && csv.bytes[1] === 0xbb && csv.bytes[2] === 0xbf && !/@example\.org/.test(csv.bytes.toString('utf8')));
ok("the formula-looking name arrives with a leading quote", csv.bytes.toString('utf8').includes(`'=SUM(1+1) UI09 ${stamp}`));
await page.getByText('CSV file was downloaded').waitFor();
await page.getByRole('checkbox', { name: /Include candidate phone and email/ }).check();
const withContact = await readDownload('Download CSV');
ok('with the box ticked the CSV has Phone/Email and real addresses', /Phone,Email/.test(withContact.bytes.toString('utf8')) && /@example\.org/.test(withContact.bytes.toString('utf8')));
const xlsx = await readDownload('Download Excel');
ok('Excel download is a zip workbook named .xlsx', xlsx.name.endsWith('.xlsx') && xlsx.bytes[0] === 0x50 && xlsx.bytes[1] === 0x4b, xlsx.name);
const audit = (await env.admin.get('/api/admin/audit?action=EXPORT_CREATED&size=3')).data;
ok('the three downloads were audited, newest with the filters', audit.items.length >= 3 && /"position": "Java"/.test(audit.items[0].details), JSON.stringify(audit.items[0]));

console.log('\n== accessibility and small screens');
const axeSrc = fs.readFileSync(require.resolve('axe-core/axe.min.js'), 'utf8');
const axe = async (label) => {
  await page.evaluate(axeSrc);
  const res = await page.evaluate(async () => (await window.axe.run(document, { runOnly: { type: 'tag', values: ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa'] } })).violations.map((v) => `${v.id}: ${v.nodes.length} (${v.nodes[0].target.join(' ')})`));
  ok(`axe: no WCAG A/AA violations on ${label}`, res.length === 0, res.join(' | '));
};
await axe('the reports page (desktop)');
await page.setViewportSize({ width: 800, height: 1280 });   // a 10" tablet, portrait
await page.waitForTimeout(400);
ok('10" tablet: no horizontal scrolling', await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth + 1));
await page.screenshot({ path: `${SP}/reports-tablet.png`, fullPage: true });
await page.setViewportSize({ width: 390, height: 844 });    // a 6" phone
await page.waitForTimeout(400);
ok('6" phone: no horizontal page scrolling', await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth + 1), String(await page.evaluate(() => document.documentElement.scrollWidth)));
await page.screenshot({ path: `${SP}/reports-phone.png`, fullPage: true });
await axe('the reports page (phone)');
ok('no console errors / uncaught exceptions', errors.length === 0, errors.join(' | '));

await browser.close();
console.log(failed ? `\n${failed} FAILED` : '\nALL PASS');
process.exit(failed ? 1 : 0);
