// Module 05 extras: inactive interviewer, metrics, "email failed" flag on the guard card, health.
import { execSync } from 'node:child_process';
import * as L from './lib.mjs';
const { check, waitFor } = L;
const env = await L.setup();
const { admin, guard } = env;
const psql = (q) => execSync(`docker exec interview-visitor-tracking-system-postgres-1 psql -U visitor -d visitor_tracker -At -c "${q}"`).toString().trim();
const rahul = env.interviewers.find((i) => /rahul/i.test(i.name));

console.log('\n== inactive interviewer: Admin is told at the FIRST alert');
await L.clearMail();
check('deactivate Rahul', (await admin.post(`/api/admin/users/${rahul.id}/deactivate`)).status === 200);
const ivs = (await L.checkIn(guard, { name: 'Extras Inactive', interviewerId: rahul.id, roomId: env.rooms[0].id }));
check('check-in for an inactive interviewer is rejected (400)', ivs.status === 400, ivs.status + ' ' + JSON.stringify(ivs.data).slice(0, 120));
check('reactivate Rahul', (await admin.post(`/api/admin/users/${rahul.id}/activate`)).status === 200);
// deactivate AFTER check-in (the realistic case: on leave)
const iv = (await L.checkIn(guard, { name: 'Extras Leave', interviewerId: rahul.id, roomId: env.rooms[1].id })).data;
await admin.post(`/api/admin/users/${rahul.id}/deactivate`);
const got = await waitFor(async () => { const m = await L.mailsAbout('Extras Leave'); return m.find((x) => x.to.includes('admin@example.com') && x.subject.startsWith('[Action needed]')); }, { timeout: 30000 });
check('Admin receives an "Action needed" email at the initial alert', !!got);
await admin.post(`/api/admin/users/${rahul.id}/activate`);

console.log('\n== guard card: "email to interviewer failed — call them"');
const alerts = (await admin.get(`/api/interviews/${iv.id}/alerts`)).data;
let card = (await guard.get(`/api/interviews/${iv.id}`)).data;
check('no email failure flag normally', card.alert && card.alert.emailFailed === false, JSON.stringify(card.alert));
psql(`update email_outbox set status='FAILED' where alert_id='${alerts[0].id}' and type='OVERTIME_ALERT'`);
card = (await guard.get(`/api/interviews/${iv.id}`)).data;
check('flag turns true when the alert email is FAILED', card.alert.emailFailed === true);

console.log('\n== metrics and health');
const m = await admin.get('/actuator/metrics/alerts_opened');
check('metric alerts_opened exists and counted', m.status === 200 && m.data.measurements[0].value >= 1, JSON.stringify(m.data).slice(0, 150));
check('metric reminders_sent exists', (await admin.get('/actuator/metrics/reminders_sent')).status === 200);
check('metric timers_overdue_count exists', (await admin.get('/actuator/metrics/timers_overdue_count')).status === 200);
check('metrics are not public', (await new L.Client().get('/actuator/metrics')).status === 401);
const h = await (await fetch(L.BASE + '/actuator/health')).json();
check('health is UP', h.status === 'UP', JSON.stringify(h));
await guard.post(`/api/interviews/${iv.id}/exit`, {});
console.log(`\n${L.failureCount() === 0 ? 'ALL PASSED' : L.failureCount() + ' FAILED'}`);
process.exit(L.failureCount() ? 1 : 0);
