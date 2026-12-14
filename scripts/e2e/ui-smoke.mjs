// Browser smoke test (real Chrome via playwright-core, fake camera). Run with:
//   npm i --no-save playwright-core            (once)
//   backend on :8080 with APP_BOOTSTRAP_SEED_DEMO=true, `npx vite` on :5173, admin password 'Strong-Pass-98765x'
//   (set by scripts/e2e/lib.mjs), and nobody else inside: clear leftovers first with
//   `node scripts/e2e/clear-inside.mjs`. Screenshots go to $SHOTS_DIR (default ./ui-shots).
// Login is rate limited (20 / 10 min / IP): restart the backend between repeated runs.
import { chromium } from 'playwright-core';
const SP = process.env.SHOTS_DIR || './ui-shots';
import fs from 'node:fs'; fs.mkdirSync(SP, { recursive: true });
const browser = await chromium.launch({ executablePath: '/usr/bin/google-chrome', headless: true,
  args: ['--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream', '--no-sandbox'] });
const results = [];
const ok = (n, c, d = '') => { results.push([n, !!c]); console.log((c ? 'PASS ' : 'FAIL ') + n + (c ? '' : '  ' + d)); };

async function login(page, email, pw) {
  await page.goto('http://localhost:5173/login');
  await page.getByLabel(/email/i).fill(email);
  await page.getByLabel(/password/i).fill(pw);
  await page.getByRole('button', { name: 'Log in' }).click();
}

// ---- admin
const actx = await browser.newContext({ viewport: { width: 1280, height: 800 } });
const ap = await actx.newPage();
const errors = [];
ap.on('pageerror', (e) => errors.push(String(e)));
ap.on('console', (m) => { if (m.type() === 'error') errors.push(m.text()); });
await login(ap, 'admin@example.com', 'Strong-Pass-98765x');
await ap.waitForURL('**/admin');
await ap.getByRole('heading', { name: 'Dashboard' }).waitFor();   // Module 08: the Admin home is the dashboard
await ap.getByRole('link', { name: 'Users' }).click();
await ap.waitForURL('**/admin/users');
await ap.getByRole('heading', { name: /users/i }).first().waitFor();
await ap.waitForTimeout(800);
ok('admin lands on Users with the seeded users', await ap.getByText('priya@example.com').first().isVisible());
await ap.screenshot({ path: SP + '/admin-users.png' });
for (const [path, name] of [['rooms', 'rooms'], ['settings', 'settings'], ['emails', 'emails'], ['audit', 'audit']]) {
  await ap.getByRole('link', { name: { rooms: 'Rooms', settings: 'Settings', emails: 'Email log', audit: 'Audit log' }[path] }).click();
  await ap.waitForURL('**/admin/' + path + '*');
  await ap.waitForTimeout(1200);
  await ap.screenshot({ path: SP + `/admin-${name}.png` });
}
ok('audit log shows rows', (await ap.getByRole('row').count()) > 2);

// ---- guard: check-in with the fake camera
const gctx = await browser.newContext({ viewport: { width: 1024, height: 768 }, permissions: ['camera'] });
const gp = await gctx.newPage();
gp.on('pageerror', (e) => errors.push('guard: ' + String(e)));
await login(gp, 'guard@example.com', 'Demo-Pass-12345');
await gp.waitForURL('**/guard');
await gp.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: 'New check-in' }).click();
await gp.waitForURL('**/guard/check-in');
await gp.waitForTimeout(1500);
await gp.screenshot({ path: SP + '/guard-checkin-empty.png' });
const stamp = Date.now().toString().slice(-8);
await gp.getByRole('textbox', { name: /^Full name/ }).fill('Browser Candidate');
await gp.getByRole('textbox', { name: /^Phone/ }).fill('+9198' + stamp);
await gp.getByRole('textbox', { name: /^Email/ }).fill(`browser.${stamp}@example.org`);
await gp.getByRole('textbox', { name: /^Position/ }).fill('QA Engineer');
await gp.getByLabel(/interviewer/i).selectOption({ label: 'Priya Interviewer' }).catch(async () => { const o = await gp.getByLabel(/interviewer/i).locator('option').allTextContents(); console.log('interviewer options', o); await gp.getByLabel(/interviewer/i).selectOption({ index: 1 }); });
await gp.getByLabel(/room/i).selectOption({ index: 1 });
const take = gp.getByRole('button', { name: /take photo/i });
ok('camera preview offers Take photo', await take.isVisible().catch(() => false));
await take.click();
await gp.waitForTimeout(500);
await gp.getByLabel(/informed/i).check();
await gp.screenshot({ path: SP + '/guard-checkin-filled.png' });
await gp.getByRole('button', { name: /save|check in|retry save/i }).first().click();
await gp.waitForTimeout(1200);
if (await gp.getByRole('button', { name: /check in anyway/i }).isVisible().catch(() => false)) { ok('occupied room asks for confirmation', true); await gp.getByRole('button', { name: /check in anyway/i }).click(); await gp.waitForTimeout(2000); }
await gp.screenshot({ path: SP + '/guard-checkin-done.png' });
ok('confirmation card shows the candidate', await gp.getByText('Browser Candidate').first().isVisible());
await gp.goto('http://localhost:5173/guard');
await gp.waitForTimeout(2000);
ok('guard dashboard lists the candidate', await gp.getByText('Browser Candidate').first().isVisible());
await gp.screenshot({ path: SP + '/guard-dashboard.png' });

// ---- interviewer sees it
const ictx = await browser.newContext({ viewport: { width: 1024, height: 768 } });
const ip = await ictx.newPage();
await login(ip, 'priya@example.com', 'Demo-Pass-12345');
await ip.waitForURL('**/interviewer');
await ip.waitForTimeout(1500);
ok('interviewer sees the candidate', await ip.getByText('Browser Candidate').first().isVisible());
await ip.screenshot({ path: SP + '/interviewer.png' });

// ---- live: guard marks exit, interviewer card disappears without reload
const card = gp;
await card.getByRole('button', { name: /mark exit/i }).first().click();
await gp.waitForTimeout(500);
await gp.screenshot({ path: SP + '/guard-exit-confirm.png' });
await gp.getByRole('button', { name: /^(yes|confirm|mark)/i }).last().click().catch(() => {});
await gp.waitForTimeout(2500);
const before = 1;
ok('guard: one Browser Candidate card gone after exit', (await gp.getByText('Browser Candidate').count()) < before);
ok('interviewer: the same card gone live (no reload)', (await ip.getByText('Browser Candidate').count()) < before);
ok('no uncaught JS errors', errors.filter((e) => !/favicon|401|404 \(Not Found\)/.test(e)).length === 0, errors.join(' | ').slice(0, 300));
await browser.close();
process.exit(results.some((r) => !r[1]) ? 1 : 0);
