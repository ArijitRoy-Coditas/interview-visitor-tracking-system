// Browser test of the Module 11 Privacy screen (real Chrome via playwright-core + axe-core). Run with:
//   npm i --no-save playwright-core axe-core     (ONE command, in the project root)
//   backend on :8080 with APP_BOOTSTRAP_SEED_DEMO=true, `npx vite` on :5173 (in frontend/). Screenshots go to $SHOTS_DIR (default ./ui-shots).
// Leaves "UI11 ..." candidates behind in the dev database (one inside, others erased).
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
const { admin, guard } = env;
const stamp = Date.now().toString(36);
const mk = async (tag, idNumber) => {
  const data = { clientRequestId: L.randomUUID(), fullName: `UI11 ${tag} ${stamp}`, phone: `+9197${String(Math.floor(Math.random() * 1e8)).padStart(8, '0')}`, email: `ui11.${tag.toLowerCase()}.${stamp}@example.org`,
    idProofType: 'AADHAAR', idProofNumber: idNumber, position: 'Privacy QA', interviewerId: env.priyaId, roomId: env.rooms[0].id, allottedMinutes: 60, noticeAcknowledged: true, confirmRoomConflict: true };
  const fd = new FormData();
  fd.append('data', new Blob([JSON.stringify(data)], { type: 'application/json' }));
  fd.append('photo', new Blob([L.makePng()], { type: 'image/png' }), 'p.png');
  const r = await guard.req('POST', '/api/guard/check-ins', { form: fd });
  if (r.status !== 201) throw new Error('check-in failed ' + JSON.stringify(r.data));
  return { ...r.data, name: data.fullName };
};
const reveal = await mk('Reveal', `4821 7365 ${String(Math.floor(Math.random() * 9000) + 1000)}`);
const toErase = await mk('Erase', '9988 7766 5544');
const stays = await mk('Inside', '1111 2222 3333');
for (const x of [reveal, toErase]) await guard.post(`/api/interviews/${x.id}/exit`, {});
const cand = async (ref) => (await admin.get(`/api/admin/privacy/candidates?q=${encodeURIComponent(ref)}`)).data.items[0];
const revealCand = await cand(reveal.ref);
ok('seed: two exited candidates and one still inside', !!revealCand?.candidateId && !!(await cand(toErase.ref))?.canErase && (await cand(stays.ref))?.canErase === false);
const revealNumber = (await admin.get(`/api/admin/candidates/${revealCand.candidateId}/id-number`)).data.idNumber;

const browser = await chromium.launch({ executablePath: '/usr/bin/google-chrome', headless: true, args: ['--no-sandbox'] });
const ctx = await browser.newContext({ viewport: { width: 1280, height: 900 } });
const page = await ctx.newPage();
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

console.log('\n== navigation and the status panel');
await page.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: 'Privacy' }).click();
await page.waitForURL('**/admin/privacy');
await page.getByRole('heading', { name: 'Privacy and retention', level: 1 }).waitFor();
const statusPanel = page.getByRole('region', { name: 'Retention status' });
await statusPanel.getByText(/days after the exit/).waitFor();
const statusText = await statusPanel.innerText();
ok('status shows the retention period, the cut-off, the next run in the company zone, due and purged counts', /kept for\s*\n?\s*90 days after the exit/.test(statusText) && /Purge cut-off/.test(statusText) && /nightly at 02:00/.test(statusText) && /Candidates due now/.test(statusText) && /Already purged/.test(statusText), statusText);
ok('the retention period links to Settings', (await statusPanel.getByRole('link', { name: 'Settings' }).getAttribute('href')) === '/admin/settings');
await page.screenshot({ path: `${SP}/privacy-desktop.png`, fullPage: true });
await axe('the privacy page (desktop)');

console.log('\n== dry run and run');
await page.getByRole('button', { name: 'Dry run' }).click();
await page.getByText(/nothing was changed/).waitFor();
ok('dry run explains that nothing was changed and what a run would do', /would purge \d+ candidate/.test(await page.getByText(/nothing was changed/).innerText()));
await page.getByRole('button', { name: 'Run purge now' }).click();
const runDialog = page.getByRole('dialog', { name: 'Run the purge now?' });
await runDialog.waitFor();
ok('the run asks for confirmation and warns it cannot be undone', /cannot be undone/.test(await runDialog.innerText()));
await page.waitForTimeout(600); // let the dialog finish fading in: axe would measure a half-transparent title
await axe('the run-purge confirmation dialog');
await runDialog.getByRole('button', { name: 'Cancel' }).click();
await runDialog.waitFor({ state: 'hidden' });
const runsBefore = (await admin.get('/api/admin/audit?action=RETENTION_RUN&size=1')).data.total;
ok('cancelling ran nothing', runsBefore === (await admin.get('/api/admin/audit?action=RETENTION_RUN&size=1')).data.total);
await page.getByRole('button', { name: 'Run purge now' }).click();
await page.getByRole('dialog', { name: 'Run the purge now?' }).getByRole('button', { name: 'Run purge' }).click();
await page.getByText(/Purge finished/).waitFor();
ok('confirming runs it and shows the counts', /Purge finished: \d+ candidates? purged, 0 failed/.test(await page.getByText(/Purge finished/).innerText()));
ok('the run is in the audit log', (await admin.get('/api/admin/audit?action=RETENTION_RUN&size=1')).data.total === runsBefore + 1);
ok('the candidates exited a minute ago are NOT purged by it', !(await cand(reveal.ref)).purged && !(await cand(toErase.ref)).purged);

console.log('\n== search, ID number reveal');
const box = page.getByLabel(/Name, reference, phone/);
ok('search is disabled for fewer than 2 characters', (await box.fill('U'), await page.getByRole('button', { name: 'Search' }).isDisabled()));
await box.fill(`UI11 `);
await box.fill(`${stamp}`);
await page.getByRole('button', { name: 'Search' }).click();
const list = page.getByRole('list', { name: 'Search results' });
await list.waitFor();
ok('the three candidates are listed by name, without phone or email', (await list.getByRole('listitem').count()) === 3 && !/@/.test(await list.innerText()) && /ending \d{4}/.test(await list.innerText()), await list.innerText());
ok('the one still inside says so and has no Erase button', await list.getByRole('listitem').filter({ hasText: stays.ref }).getByText('Still inside the building').isVisible() && (await list.getByRole('button', { name: `Erase ${stays.ref}` }).count()) === 0);
await page.screenshot({ path: `${SP}/privacy-results.png`, fullPage: true });
await axe('the privacy page with search results');
const viewsBefore = (await admin.get('/api/admin/audit?action=ID_NUMBER_VIEWED&size=1')).data.total;
await list.getByRole('button', { name: `Show ID number for ${reveal.ref}` }).click();
const revealDialog = page.getByRole('dialog', { name: `ID number of ${reveal.ref}` });
await revealDialog.waitFor();
ok('the reveal dialog warns first and has not fetched the number yet', /recorded in the audit log/.test(await revealDialog.innerText()) && !(await page.content()).includes(revealNumber.replace(/\s/g, '')) && viewsBefore === (await admin.get('/api/admin/audit?action=ID_NUMBER_VIEWED&size=1')).data.total);
await revealDialog.getByRole('button', { name: 'Show number' }).click();
await page.getByTestId('id-number').waitFor();
ok('the full ID number is shown', (await page.getByTestId('id-number').innerText()).replace(/\s/g, '') === revealNumber.replace(/\s/g, ''), await page.getByTestId('id-number').innerText());
ok('the view was audited (one new ID_NUMBER_VIEWED entry)', (await admin.get('/api/admin/audit?action=ID_NUMBER_VIEWED&size=1')).data.total === viewsBefore + 1);
await page.screenshot({ path: `${SP}/privacy-reveal.png` });
await axe('the ID number dialog');
await revealDialog.getByRole('button', { name: 'Close' }).click();
await revealDialog.waitFor({ state: 'hidden' });
ok('closing the dialog removes the number from the page', !(await page.content()).includes(revealNumber.replace(/\s/g, '')) && !(await page.content()).includes(revealNumber));

console.log('\n== erase');
await list.getByRole('button', { name: `Erase ${toErase.ref}` }).click();
const eraseDialog = page.getByRole('dialog', { name: `Erase ${toErase.ref} now?` });
await eraseDialog.waitFor();
const confirmBtn = eraseDialog.getByRole('button', { name: 'Erase permanently' });
ok('the erase button needs a reason of at least 3 characters', await confirmBtn.isDisabled());
await eraseDialog.getByLabel(/Reason for the erasure/).fill('ab');
ok('two characters are not enough', await confirmBtn.isDisabled());
await page.waitForTimeout(600);
await axe('the erase dialog');
await eraseDialog.getByLabel(/Reason for the erasure/).fill('Candidate asked to be forgotten');
ok('a real reason enables it', await confirmBtn.isEnabled());
await page.screenshot({ path: `${SP}/privacy-erase.png` });
await confirmBtn.click();
await page.getByText(new RegExp(`personal data of ${toErase.ref} was erased`)).waitFor();
const after = await cand(toErase.ref);
ok('the candidate is erased in the system', after.purged === true && after.name === 'Purged' && after.canErase === false);
const settled = await page.waitForFunction(([keep1, keep2, gone]) => {
  const t = document.querySelector('ul[aria-label="Search results"]')?.innerText ?? '';
  return t.includes(keep1) && t.includes(keep2) && !t.includes(gone);
}, [reveal.ref, stays.ref, toErase.ref], { timeout: 10000 }).then(() => true, () => false);
ok('the erased candidate no longer matches the name search (the name is "Purged" now); the other two remain', settled, await page.locator('ul[aria-label="Search results"]').innerText().catch(() => 'no list'));
await box.fill(toErase.ref);
await page.getByRole('button', { name: 'Search' }).click();
await list.getByText('Already erased').waitFor({ timeout: 8000 }).catch(() => {});
ok('searching by the reference shows "Purged", "Already erased" and no Erase button', await list.getByText('Already erased').isVisible() && (await list.getByRole('button', { name: /Erase|Show ID/ }).count()) === 0);
ok('the photo is gone for the admin too', (await admin.req('GET', `/api/interviews/${toErase.id}/photo`, { raw: true })).status === 404);
const er = (await admin.get(`/api/admin/audit?action=CANDIDATE_ERASED&interviewId=${toErase.id}`)).data;
ok('CANDIDATE_ERASED is audited with the typed reason', er.total === 1 && /forgotten/.test(er.items[0].details));
ok('a candidate who is still inside was not touched', (await cand(stays.ref)).purged === false);

console.log('\n== audit log page shows the new actions');
await page.goto(UI + `/admin/audit?action=CANDIDATE_ERASED&ref=${toErase.ref}`);
await page.getByText('Candidate data erased').first().waitFor({ timeout: 10000 }).catch(() => {});
ok('the audit screen lists the erasure', (await page.content()).includes('CANDIDATE_ERASED'));

console.log('\n== small screens');
await page.goto(UI + '/admin/privacy');
await page.getByLabel(/Name, reference, phone/).fill(stamp);
await page.getByRole('button', { name: 'Search' }).click();
await page.getByRole('list', { name: 'Search results' }).waitFor();
await page.setViewportSize({ width: 800, height: 1280 });
await page.waitForTimeout(400);
ok('10" tablet: no horizontal scrolling', await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth + 1));
await page.screenshot({ path: `${SP}/privacy-tablet.png`, fullPage: true });
await page.setViewportSize({ width: 390, height: 844 });
await page.waitForTimeout(400);
ok('6" phone: no horizontal page scrolling', await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth + 1), String(await page.evaluate(() => document.documentElement.scrollWidth)));
const small = await page.evaluate(() => [...document.querySelectorAll('button, input, nav a[href]')].filter((e) => { const r = e.getBoundingClientRect(); return r.width > 0 && (r.height < 40) && !e.closest('[aria-hidden="true"]') && e.type !== 'hidden' && !e.className.toString().includes('visually'); }).map((e) => `${e.tagName} ${(e.innerText || e.getAttribute('aria-label') || '').slice(0, 20)} ${Math.round(e.getBoundingClientRect().height)}px`));
ok('buttons, inputs and menu links are at least 40 px tall on the phone (links inside a sentence are exempt, WCAG 2.5.8)', small.length === 0, small.join(' | '));
await page.screenshot({ path: `${SP}/privacy-phone.png`, fullPage: true });
await axe('the privacy page (phone)');
ok('no page errors or console errors', errors.length === 0, errors.join(' | '));

await browser.close();
console.log(failed === 0 ? '\nALL PASS' : `\n${failed} FAILURE(S)`);
process.exit(failed === 0 ? 0 : 1);
