import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import SystemHealthPage from './SystemHealthPage';
import { fail, mockFetch, renderAdmin } from '../adminTestUtils';

const timers = (o: object = {}) => ({
  scheduler: 'RUNNING', pending: { deadline: 3, reminder: 2, autostart: 1 }, overdue: { deadlines: 0, reminders: 0 },
  lastReconcile: { at: '2026-12-15T10:00:00Z', deadlines: 0, reminders: 0, autoStarts: 0, recreated: 1 }, ...o,
});
const health = (o: object = {}) => ({ status: 'UP', components: { db: { status: 'UP' }, diskSpace: { status: 'UP' } }, ...o });
const emails = (o: object = {}) => ({ PENDING: 1, SENDING: 0, SENT: 20, FAILED: 0, SUPERSEDED: 2, ...o });
const METRIC_VALUES: Record<string, number> = {
  alerts_opened: 11, reminders_sent: 22, escalations: 33, alerts_exhausted: 0, handler_errors: 44, timers_overdue_count: 0,
};
const metricHandlers = () => Object.fromEntries(Object.entries(METRIC_VALUES).map(([k, v]) =>
  [`GET /actuator/metrics/${k}`, () => ({ name: k, measurements: [{ statistic: 'COUNT', value: v }] })]));
const base = () => ({
  'GET /actuator/health': () => health(),
  'GET /api/admin/system/timers': () => timers(),
  'GET /api/admin/emails/stats': () => emails(),
  ...metricHandlers(),
});
const panel = (name: string) => screen.getByRole('region', { name });

describe('SystemHealthPage', () => {
  it('healthy: overall UP with icon + text, components, scheduler, pending counts, last reconcile, no warnings', async () => {
    mockFetch(base());
    renderAdmin(<SystemHealthPage />);
    expect(screen.getByRole('heading', { level: 1, name: 'System health' })).toBeInTheDocument();
    const overall = await screen.findByRole('region', { name: 'Overall status' });
    expect(await within(overall).findByRole('status')).toHaveTextContent('UP');
    expect(within(overall).getByText('All checked components are working.')).toBeInTheDocument();
    expect(within(overall).getByText('db').nextSibling).toHaveTextContent('UP');
    expect(within(overall).getByText('diskSpace').nextSibling).toHaveTextContent('UP');
    const tm = await screen.findByRole('region', { name: 'Timers and scheduler' });
    expect(await within(tm).findByText('Scheduler')).toBeInTheDocument();
    expect(within(tm).getByText('Scheduler').nextSibling).toHaveTextContent('RUNNING');
    expect(within(tm).getByText('Deadline timers').nextSibling).toHaveTextContent('3 pending');
    expect(within(tm).getByText('Reminder timers').nextSibling).toHaveTextContent('2 pending');
    expect(within(tm).getByText('Auto-start timers').nextSibling).toHaveTextContent('1 pending');
    expect(within(tm).getByText('Last reconcile').nextSibling).toHaveTextContent(/15 Dec \d\d:\d\d:\d\d/);
    expect(within(tm).getByText('Last reconcile').nextSibling).toHaveTextContent('re-created 1 trigger');
    expect(within(tm).queryByText(/overdue:/)).not.toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'Show the failed emails' })).not.toBeInTheDocument();
    expect(screen.getAllByRole('heading', { level: 2 }).map((h) => h.textContent)).toEqual(['Overall status', 'Timers and scheduler', 'Counters since the server started', 'Email outbox (last 7 days)']);
  });

  it('a DOWN health answer (HTTP 503 with a body) is shown, not treated as a load error', async () => {
    mockFetch({ ...base(), 'GET /actuator/health': () => fail503() });
    renderAdmin(<SystemHealthPage />);
    const overall = await screen.findByRole('region', { name: 'Overall status' });
    expect(await within(overall).findByRole('status')).toHaveTextContent('DOWN');
    expect(within(overall).getByText('At least one component is not working properly.')).toBeInTheDocument();
    expect(within(overall).getByText('db').nextSibling).toHaveTextContent('DOWN');
    expect(within(overall).getByText('diskSpace').nextSibling).toHaveTextContent('UP');
    expect(within(overall).queryByRole('alert')).not.toBeInTheDocument();
  });

  it('shows a warning when timers are overdue', async () => {
    mockFetch({ ...base(), 'GET /api/admin/system/timers': () => timers({ overdue: { deadlines: 2, reminders: 1 } }) });
    renderAdmin(<SystemHealthPage />);
    expect(await screen.findByText(/3 timers are overdue/)).toBeInTheDocument();
    const tm = panel('Timers and scheduler');
    expect(within(tm).getByText('Overdue deadlines').nextSibling).toHaveTextContent('2 overdue');
    expect(within(tm).getByText('Overdue reminders').nextSibling).toHaveTextContent('1 overdue');
  });

  it('one source failing shows an error for that panel only; the others still render, and Retry reloads it', async () => {
    let n = 0;
    mockFetch({ ...base(), 'GET /api/admin/system/timers': () => (++n === 1 ? fail(500, 'ERROR', 'Timers exploded') : timers()) });
    renderAdmin(<SystemHealthPage />);
    const tm = await screen.findByRole('region', { name: 'Timers and scheduler' });
    expect(await within(tm).findByRole('alert')).toHaveTextContent('Timers exploded');
    const overall = panel('Overall status');
    expect(await within(overall).findByRole('status')).toHaveTextContent('UP');
    expect(within(overall).queryByRole('alert')).not.toBeInTheDocument();
    expect(await within(panel('Email outbox (last 7 days)')).findByText('SENT')).toBeInTheDocument();
    expect(await within(panel('Counters since the server started')).findByText('Alerts opened')).toBeInTheDocument();
    await userEvent.setup().click(within(tm).getByRole('button', { name: 'Retry' }));
    expect(await within(tm).findByText('3 pending')).toBeInTheDocument();
  });

  it('a health endpoint that is not readable (403) is an error for the status panel only', async () => {
    mockFetch({ ...base(), 'GET /actuator/health': () => fail(403, 'FORBIDDEN', 'no') });
    renderAdmin(<SystemHealthPage />);
    const overall = await screen.findByRole('region', { name: 'Overall status' });
    expect(await within(overall).findByRole('alert')).toHaveTextContent('not allowed');
    expect(await within(panel('Timers and scheduler')).findByText('RUNNING')).toBeInTheDocument();
  });

  it('failed emails are highlighted and link to the filtered email log; the other counts are listed', async () => {
    mockFetch({ ...base(), 'GET /api/admin/emails/stats': () => emails({ FAILED: 4 }) });
    renderAdmin(<SystemHealthPage />);
    const link = await screen.findByRole('link', { name: 'Show the failed emails' });
    expect(link).toHaveAttribute('href', '/admin/emails?status=FAILED');
    expect(screen.getByText(/4 emails failed to send/)).toBeInTheDocument();
    const em = panel('Email outbox (last 7 days)');
    expect(within(em).getByText('FAILED').nextSibling).toHaveTextContent('Failed4');
    expect(within(em).getByText('SENT').nextSibling).toHaveTextContent('Sent20');
    expect(within(em).getByText('PENDING').nextSibling).toHaveTextContent('Pending1');
    expect(within(em).getByText('SUPERSEDED').nextSibling).toHaveTextContent('Superseded2');
  });

  it('shows the counters from the metrics endpoints; a missing one says so', async () => {
    mockFetch({ ...base(), 'GET /actuator/metrics/escalations': () => fail(404, 'NOT_FOUND', 'x') });
    renderAdmin(<SystemHealthPage />);
    const m = await screen.findByRole('region', { name: 'Counters since the server started' });
    expect(await within(m).findByText('Alerts opened')).toBeInTheDocument();
    expect(within(m).getByText('Alerts opened').nextSibling).toHaveTextContent('11');
    expect(within(m).getByText('Reminders sent').nextSibling).toHaveTextContent('22');
    expect(within(m).getByText('Escalations').nextSibling).toHaveTextContent('Not available');
    expect(within(m).getByText('Handler errors').nextSibling).toHaveTextContent('44');
    expect(within(m).getByText('Alerts exhausted').nextSibling).toHaveTextContent('0');
    expect(within(m).getByText('Overdue timers (now)').nextSibling).toHaveTextContent('0');
  });

  it('Refresh reloads every source and the buttons are at least 44 px tall', async () => {
    const calls = mockFetch(base());
    renderAdmin(<SystemHealthPage />);
    await screen.findByText('Alerts opened');
    await screen.findByText('SENT');
    const count = () => calls.length;
    const before = count();
    expect(before).toBe(9); // health, timers, emails, 6 metrics
    const btn = screen.getByRole('button', { name: 'Refresh' });
    expect(btn).toHaveStyle({ minHeight: '44px' });
    await userEvent.setup().click(btn);
    await vi.waitFor(() => expect(count()).toBe(before * 2));
    expect(calls.filter((c) => c.path === '/actuator/health')).toHaveLength(2);
    expect(calls.filter((c) => c.path === '/api/admin/system/timers')).toHaveLength(2);
    expect(calls.filter((c) => c.path === '/api/admin/emails/stats')).toHaveLength(2);
    expect(calls.filter((c) => c.path.startsWith('/actuator/metrics/'))).toHaveLength(12);
  });
});

function fail503() {
  return { __status: 503, body: { status: 'DOWN', components: { db: { status: 'DOWN' }, diskSpace: { status: 'UP' } } } };
}
