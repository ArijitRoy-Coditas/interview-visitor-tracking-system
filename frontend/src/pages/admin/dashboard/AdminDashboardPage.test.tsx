import { act, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { LiveProvider } from '../../../live/LiveContext';
import type { InterviewCard } from '../../../types';
import { fail, mockFetch, renderAdmin, type Call } from '../adminTestUtils';
import AdminDashboardPage from './AdminDashboardPage';
import type { AdminDetail } from './adminTypes';

function Where() { const l = useLocation(); return <output data-testid="where">{l.search}</output>; }
const search = () => screen.getByTestId('where').textContent ?? '';
const page = (route = '/admin') => renderAdmin(<><AdminDashboardPage /><Where /></>, route);

let n = 0;
const card = (o: Partial<InterviewCard> = {}): InterviewCard => ({
  id: `iv-${++n}`, ref: `IV-2026-${String(n).padStart(4, '0')}`, candidateName: `Candidate ${n}`, position: 'Java Developer', interviewerId: 'u-ivy', interviewerName: 'Ivy Interviewer',
  roomId: 'r-1', roomName: 'Room 1A', status: 'IN_INTERVIEW', allottedMinutes: 60, extensionsUsed: 0, maxExtensions: 2, currentCycleNo: 0, deadlineAt: '2099-01-01T10:00:00Z',
  checkedInAt: '2026-12-14T10:00:00Z', startedAt: null, overtimeStartedAt: null, terminatedAt: null, exitedAt: null, exitType: null, exitTimeBackdated: false, leftFlag: false,
  canExtend: false, extendBlockedReason: null, alert: null, photoUrl: null, serverNow: '2026-12-14T10:30:00Z', version: 1, ...o,
});
const openAlert = { id: 'al-1', status: 'OPEN' as const, openedAt: '2026-12-14T11:00:00Z', remindersSent: 1, maxReminders: 5, escalatedAt: null, exhaustedAt: null, acknowledgedAt: null, ackMethod: null, emailFailed: false };

const kpis = { insideNow: 12, overtime: 2, terminated: 1, checkInsToday: 30, emailsFailed: 3, unacknowledgedAlerts: 2, serverNow: '2026-12-14T10:30:00Z' };
const settings = { companyTimezone: 'Asia/Kolkata', defaultInterviewMinutes: 60, extensionMinutes: 15, maxExtensions: 2, retentionDays: 90 };
const paged = <T,>(items: T[], total = items.length) => ({ items, total, page: 0, size: 25 });

const detailOf = (c: InterviewCard, o: Partial<AdminDetail> = {}): AdminDetail => ({
  card: c, candidate: { phone: '+91 98765 43210', email: 'asha@mail.test', idProofType: 'PASSPORT', idProofLast4: '4321', purged: false }, checkedInBy: 'Gary Guard',
  extensions: [{ extensionNo: 1, minutes: 15, extendedBy: 'Gary Guard', extendedAt: '2026-12-14T11:05:00Z', previousDeadline: '2026-12-14T11:00:00Z', newDeadline: '2026-12-14T11:15:00Z' }],
  alerts: [{ id: 'al-1', cycleNo: 1, status: 'ACKNOWLEDGED', openedAt: '2026-12-14T11:00:00Z', remindersSent: 2, maxReminders: 5, acknowledgedAt: '2026-12-14T11:03:00Z', acknowledgedBy: 'Ivy Interviewer', ackMethod: 'EMAIL_LINK' }],
  emails: [{ id: 'e1', type: 'OVERTIME_ALERT', status: 'SENT', to: 'ivy@example.com', subject: 'Overtime', attempts: 1, createdAt: '2026-12-14T11:00:00Z', sentAt: '2026-12-14T11:00:02Z' }],
  ...o,
});
const timeline = [{ at: '2026-12-14T10:00:00Z', time: '14 Dec 15:30:00', action: 'CHECKED_IN', actor: 'Gary Guard', text: 'Checked in at the gate by Gary Guard' }];

function base(extra: Record<string, (c: Call) => unknown> = {}) {
  return {
    'GET /api/admin/dashboard': () => kpis,
    'GET /api/settings/public': () => settings,
    'GET /api/admin/users': () => [{ id: 'u-ivy', name: 'Ivy Interviewer', role: 'INTERVIEWER', active: true }, { id: 'u-old', name: 'Olga Old', role: 'INTERVIEWER', active: false }],
    'GET /api/admin/rooms': () => [{ id: 'r-1', name: 'Room 1A', active: true }, { id: 'r-2', name: 'Room 2B', active: false }],
    ...extra,
  };
}
const interviewCalls = (calls: Call[]) => calls.filter((c) => c.path === '/api/admin/interviews');
const last = <T,>(xs: T[]): T => xs[xs.length - 1];
const lastInterviewQuery = (calls: Call[]) => Object.fromEntries(new URL(last(interviewCalls(calls)).url, 'http://x').searchParams);

beforeEach(() => { n = 0; });

describe('Admin dashboard: key figures', () => {
  it('shows the six counters, each linking to the matching view', async () => {
    mockFetch(base({ 'GET /api/admin/interviews': () => paged([]) }));
    page();
    const tiles = within(await screen.findByRole('list', { name: 'Key figures' })).getAllByRole('link');
    // the accessible name is the visible text (label, then figure): a different aria-label fails WCAG 2.5.3 "label in name"
    expect(tiles.map((t) => t.textContent)).toEqual(['Inside now12', 'In overtime2', 'Terminated1', 'Check-ins today30', 'Unacknowledged alerts2', 'Emails failed (7 days)3']);
    tiles.forEach((t) => expect(t).not.toHaveAttribute('aria-label'));
    expect(screen.getByRole('link', { name: /^In overtime/ })).toHaveAttribute('href', '/admin?status=OVERTIME');
    expect(screen.getByRole('link', { name: /^Terminated/ })).toHaveAttribute('href', '/admin?status=TERMINATED');
    expect(screen.getByRole('link', { name: /^Emails failed/ })).toHaveAttribute('href', '/admin/emails?status=FAILED'); // the Email log shows every failure, also invites without an interview
    expect(screen.getByRole('link', { name: /^Inside now/ })).toHaveAttribute('href', '/admin?status=CHECKED_IN,IN_INTERVIEW,OVERTIME,EXTENDED,TERMINATED');
    expect(screen.getByRole('link', { name: /^Check-ins today/ }).getAttribute('href')).toMatch(/^\/admin\?from=(\d{4}-\d\d-\d\d)&to=\1$/);
  });

  it('a tile that needs attention carries an icon, not only a colour; a zero tile does not', async () => {
    mockFetch(base({ 'GET /api/admin/dashboard': () => ({ ...kpis, terminated: 0 }), 'GET /api/admin/interviews': () => paged([]) }));
    page();
    const overtime = await screen.findByRole('link', { name: /^In overtime/ });
    expect(overtime.querySelector('svg')).not.toBeNull();
    expect(screen.getByRole('link', { name: /^Terminated/ }).querySelector('svg')).toBeNull();
  });

  it('clicking a tile filters the table through the URL', async () => {
    const calls = mockFetch(base({ 'GET /api/admin/interviews': () => paged([card()]) }));
    page();
    await userEvent.click(await screen.findByRole('link', { name: /^Terminated/ }));
    await waitFor(() => expect(lastInterviewQuery(calls).status).toBe('TERMINATED'));
    expect(search()).toBe('?status=TERMINATED');
  });

  it('shows an error with retry when the figures cannot be loaded', async () => {
    mockFetch(base({ 'GET /api/admin/dashboard': () => fail(500, 'INTERNAL_ERROR', 'Figures unavailable.'), 'GET /api/admin/interviews': () => paged([]) }));
    page();
    expect(await screen.findByText('Figures unavailable.')).toBeInTheDocument();
  });
});

describe('Admin dashboard: interview table', () => {
  it('lists interviews with status, flags, 24-hour company-zone check-in time and the exit time', async () => {
    mockFetch(base({
      'GET /api/admin/interviews': () => paged([
        card({ candidateName: 'Asha Verma', status: 'OVERTIME', alert: openAlert }),
        card({ candidateName: 'Rahul Shah', status: 'OVERTIME', alert: { ...openAlert, emailFailed: true } }),
        card({ candidateName: 'Neha Rao', status: 'EXITED', exitedAt: '2026-12-14T11:30:00Z' }),
        card({ candidateName: 'Ravi Kumar', status: 'TERMINATED' }),
      ]),
    }));
    page();
    expect(await screen.findByRole('button', { name: /Open details of Asha Verma/ })).toBeInTheDocument();
    const rows = within(screen.getByRole('table', { name: 'Interviews' })).getAllByRole('row');
    expect(rows).toHaveLength(5);
    const asha = rows[1];
    expect(within(asha).getByText('IV-2026-0001')).toBeInTheDocument();
    expect(within(asha).getByText('Ivy Interviewer')).toBeInTheDocument();
    expect(within(asha).getByText('Room 1A')).toBeInTheDocument();
    expect(within(asha).getByText('OVERTIME')).toBeInTheDocument();
    expect(within(asha).getByText('Waiting for acknowledgement')).toBeInTheDocument();
    expect(within(asha).getByText('14 Dec 15:30')).toBeInTheDocument();                  // 10:00Z in Asia/Kolkata, 24-hour clock
    expect(within(rows[2]).getByText('Alert email failed')).toBeInTheDocument();
    expect(within(rows[3]).getByText('Exited 14 Dec 17:00')).toBeInTheDocument();
    expect(within(rows[4]).getByText('Must leave')).toBeInTheDocument();
    expect(within(asha).getByRole('timer')).toBeInTheDocument();                           // a live countdown while inside
  });

  it('first request: newest check-in first, page 1, 25 rows; and the unfiltered table has no filter parameters', async () => {
    const calls = mockFetch(base({ 'GET /api/admin/interviews': () => paged([card()]) }));
    page();
    await screen.findByRole('table', { name: 'Interviews' });
    expect(lastInterviewQuery(calls)).toEqual({ sort: 'checkedInAt,desc', page: '0', size: '25' });
  });

  it('filters build the query and the URL (bookmarkable) and go back to page 1', async () => {
    const calls = mockFetch(base({ 'GET /api/admin/interviews': () => paged([card()], 80) }));
    page('/admin?page=2');
    await screen.findByRole('table', { name: 'Interviews' });
    await userEvent.type(screen.getByLabelText('From date'), '2026-05-01');
    await userEvent.type(screen.getByLabelText('To date'), '2026-05-31');
    await userEvent.click(screen.getByRole('combobox', { name: 'Interviewer' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Ivy Interviewer' }));
    await userEvent.click(screen.getByRole('combobox', { name: 'Room' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Room 2B (inactive)' }));      // inactive rooms still hold old interviews
    await userEvent.click(screen.getByRole('combobox', { name: 'Status' }));
    const list = await screen.findByRole('listbox');
    await userEvent.click(within(list).getByRole('option', { name: 'OVERTIME' }));
    await userEvent.click(within(list).getByRole('option', { name: 'TERMINATED' }));
    await userEvent.keyboard('{Escape}');
    await userEvent.type(screen.getByLabelText('Search name or reference'), 'asha');
    await waitFor(() => expect(lastInterviewQuery(calls)).toEqual({
      from: '2026-05-01', to: '2026-05-31', interviewerId: 'u-ivy', roomId: 'r-2', status: 'OVERTIME,TERMINATED', q: 'asha', sort: 'checkedInAt,desc', page: '0', size: '25',
    }));
    const url = new URLSearchParams(search());
    expect(Object.fromEntries(url)).toEqual({ from: '2026-05-01', to: '2026-05-31', interviewerId: 'u-ivy', roomId: 'r-2', status: 'OVERTIME,TERMINATED', q: 'asha' }); // no page=2 any more
  }, 30000);

  it('starts from the filters in the URL and Clear filters resets everything', async () => {
    const calls = mockFetch(base({ 'GET /api/admin/interviews': () => paged([card()]) }));
    page('/admin?status=EXITED&q=IV-9&sort=room,asc&page=1');
    await screen.findByRole('table', { name: 'Interviews' });
    expect(lastInterviewQuery(calls)).toEqual({ status: 'EXITED', q: 'IV-9', sort: 'room,asc', page: '1', size: '25' });
    expect(screen.getByLabelText('Search name or reference')).toHaveValue('IV-9');
    await userEvent.click(screen.getByRole('button', { name: 'Clear filters' }));
    await waitFor(() => expect(search()).toBe(''));
    await waitFor(() => expect(lastInterviewQuery(calls)).toEqual({ sort: 'checkedInAt,desc', page: '0', size: '25' }));
    expect(screen.getByLabelText('Search name or reference')).toHaveValue('');
  });

  it('a from date after the to date shows an error and does not query', async () => {
    const calls = mockFetch(base({ 'GET /api/admin/interviews': () => paged([]) }));
    page('/admin?from=2026-06-01&to=2026-05-01');
    expect(await screen.findByText(/must not be after/)).toBeInTheDocument();
    expect(interviewCalls(calls)).toHaveLength(0);
  });

  it('sorts by a header: ascending, then descending, and marks it with aria-sort', async () => {
    const calls = mockFetch(base({ 'GET /api/admin/interviews': () => paged([card()]) }));
    page();
    await screen.findByRole('table', { name: 'Interviews' });
    expect(screen.getByRole('columnheader', { name: 'Checked in' })).toHaveAttribute('aria-sort', 'descending');
    await userEvent.click(within(screen.getByRole('columnheader', { name: 'Candidate' })).getByRole('button'));
    await waitFor(() => expect(lastInterviewQuery(calls).sort).toBe('candidate,asc'));
    expect(screen.getByRole('columnheader', { name: 'Candidate' })).toHaveAttribute('aria-sort', 'ascending');
    await userEvent.click(within(screen.getByRole('columnheader', { name: 'Candidate' })).getByRole('button'));
    await waitFor(() => expect(lastInterviewQuery(calls).sort).toBe('candidate,desc'));
    expect(search()).toBe('?sort=candidate%2Cdesc');
    await userEvent.click(within(screen.getByRole('columnheader', { name: 'Checked in' })).getByRole('button')); // back to the date column
    await waitFor(() => expect(lastInterviewQuery(calls).sort).toBe('checkedInAt,desc'));
    expect(search()).toBe(''); // the default is not written to the URL
  });

  it('pages on the server', async () => {
    const calls = mockFetch(base({ 'GET /api/admin/interviews': () => paged([card()], 120) }));
    page();
    await screen.findByText('1-25 of 120');
    await userEvent.click(screen.getByRole('button', { name: 'Next' }));
    await waitFor(() => expect(lastInterviewQuery(calls).page).toBe('1'));
    expect(search()).toBe('?page=1');
  });

  it('shows the empty state and the error state with retry', async () => {
    mockFetch(base({ 'GET /api/admin/interviews': () => paged([]) }));
    const first = page();
    expect(await screen.findByText('No interviews match these filters.')).toBeInTheDocument();
    first.unmount();
    mockFetch(base({ 'GET /api/admin/interviews': () => fail(500, 'INTERNAL_ERROR', 'Interviews unavailable.') }));
    page();
    expect(await screen.findByText('Interviews unavailable.')).toBeInTheDocument();
  });
});

describe('Admin dashboard: needs review', () => {
  const item = (reasons: string[], o: Partial<InterviewCard> = {}) => ({ card: card({ status: 'EXITED', exitedAt: '2026-12-14T12:00:00Z', ...o }), reasons });

  it('lists the reasons as text chips and asks for the last 7 days by default', async () => {
    const calls = mockFetch(base({
      'GET /api/admin/interviews/needs-review': () => paged([
        item(['AUTO_CLOSED', 'EMAIL_FAILED'], { candidateName: 'Asha Verma' }), item(['ALERT_EXHAUSTED']), item(['BACKDATED_EXIT']), item(['ADMIN_FORCED']),
      ]),
    }));
    page('/admin?tab=review');
    expect(await screen.findByText('Auto-closed at end of day')).toBeInTheDocument();
    expect(screen.getByText('Email failed')).toBeInTheDocument();
    expect(screen.getByText('Interviewer never answered')).toBeInTheDocument();
    expect(screen.getByText('Exit time back-dated')).toBeInTheDocument();
    expect(screen.getByText('Closed by an Admin')).toBeInTheDocument();
    const req = calls.find((c) => c.path === '/api/admin/interviews/needs-review')!;
    expect(Object.fromEntries(new URL(req.url, 'http://x').searchParams)).toEqual({ days: '7', page: '0', size: '25' });
    expect(interviewCalls(calls)).toHaveLength(0); // the other tab's table is not loaded
  });

  it('the window can be widened and the choice is kept in the URL', async () => {
    const calls = mockFetch(base({ 'GET /api/admin/interviews/needs-review': () => paged([item(['AUTO_CLOSED'])]) }));
    page('/admin?tab=review');
    await screen.findByText('Auto-closed at end of day');
    await userEvent.click(screen.getByRole('combobox', { name: 'Checked in during the last' }));
    await userEvent.click(await screen.findByRole('option', { name: '30 days' }));
    await waitFor(() => expect(new URL(last(calls.filter((c) => c.path.endsWith('needs-review'))).url, 'http://x').searchParams.get('days')).toBe('30'));
    expect(search()).toContain('days=30');
  });

  it('says so when nothing needs review', async () => {
    mockFetch(base({ 'GET /api/admin/interviews/needs-review': () => paged([]) }));
    page('/admin?tab=review');
    expect(await screen.findByText('Nothing needs review in the last 7 days.')).toBeInTheDocument();
  });

  it('switching tabs keeps the filters of the table', async () => {
    mockFetch(base({ 'GET /api/admin/interviews': () => paged([card()]), 'GET /api/admin/interviews/needs-review': () => paged([]) }));
    page('/admin?status=EXITED');
    await screen.findByRole('table', { name: 'Interviews' });
    await userEvent.click(screen.getByRole('tab', { name: 'Needs review' }));
    await waitFor(() => expect(search()).toBe('?status=EXITED&tab=review'));
    await userEvent.click(screen.getByRole('tab', { name: 'All interviews' }));
    await waitFor(() => expect(search()).toBe('?status=EXITED'));
  });
});

describe('Admin dashboard: detail drawer', () => {
  const asha = () => card({ id: 'iv-asha', candidateName: 'Asha Verma', status: 'OVERTIME', alert: openAlert, photoUrl: null });

  function withDetail(c: InterviewCard, o: Partial<AdminDetail> = {}, extra: Record<string, (x: Call) => unknown> = {}) {
    return mockFetch(base({
      'GET /api/admin/interviews': () => paged([c]),
      [`GET /api/admin/interviews/${c.id}`]: () => detailOf(c, o),
      [`GET /api/interviews/${c.id}/timeline`]: () => timeline,
      ...extra,
    }));
  }

  it('opens from a row, shows contact data (ID as last 4 only), histories and timeline, and writes the id to the URL', async () => {
    const c = asha();
    withDetail(c);
    page();
    await userEvent.click(await screen.findByRole('button', { name: /Open details of Asha Verma/ }));
    const drawer = await screen.findByRole('dialog', { name: 'Asha Verma' });
    expect(within(drawer).getByText('+91 98765 43210')).toBeInTheDocument();
    expect(within(drawer).getByText('asha@mail.test')).toBeInTheDocument();
    expect(within(drawer).getByText('passport ending 4321')).toBeInTheDocument();
    expect(within(drawer).getByText('Gary Guard', { selector: 'dd' })).toBeInTheDocument();          // checked in by
    expect(within(drawer).getByText(/\+15 min by Gary Guard/)).toBeInTheDocument();                  // extension history
    expect(within(drawer).getByText(/acknowledged by Ivy Interviewer \(email link\)/)).toBeInTheDocument();
    expect(within(drawer).getByText(/overtime alert to ivy@example.com/i)).toBeInTheDocument();
    expect(await within(drawer).findByText(/Checked in at the gate by Gary Guard/)).toBeInTheDocument();
    expect(search()).toBe('?iv=iv-asha');
    expect(within(drawer).getByText('AV')).toBeInTheDocument();                                      // no photo: initials, the card never breaks
  });

  it('a bookmarked link with ?iv= opens the drawer at load, and Close removes it', async () => {
    const c = asha();
    withDetail(c);
    page('/admin?iv=iv-asha');
    const drawer = await screen.findByRole('dialog', { name: 'Asha Verma' });
    await userEvent.click(within(drawer).getByRole('button', { name: 'Close details' }));
    await waitFor(() => expect(search()).toBe(''));
  });

  it('shows an error with retry when the detail cannot be loaded', async () => {
    mockFetch(base({ 'GET /api/admin/interviews': () => paged([]), 'GET /api/admin/interviews/iv-x': () => fail(404, 'NOT_FOUND', 'Interview not found') }));
    page('/admin?iv=iv-x');
    expect(await screen.findByText('Interview not found')).toBeInTheDocument();
  });

  it('a purged candidate shows no contact fields', async () => {
    const c = card({ id: 'iv-p', candidateName: 'Purged' });
    withDetail(c, { candidate: { purged: true } });
    page('/admin?iv=iv-p');
    const drawer = await screen.findByRole('dialog', { name: 'Purged' });
    expect(await within(drawer).findByText('Removed (retention)')).toBeInTheDocument();
    expect(within(drawer).queryByText('Phone')).toBeNull();
    expect(within(drawer).queryByText('Email')).toBeNull();
  });

  describe('Admin actions', () => {
    it('Acknowledge on behalf needs a reason, sends it, closes the dialog and reloads', async () => {
      const c = asha();
      const calls = withDetail(c, {}, { 'POST /api/admin/alerts/al-1/acknowledge': () => ({ result: 'ACKNOWLEDGED' }) });
      page('/admin?iv=iv-asha');
      const drawer = await screen.findByRole('dialog', { name: 'Asha Verma' });
      await userEvent.click(await within(drawer).findByRole('button', { name: 'Acknowledge on behalf' }));
      const dlg = await screen.findByRole('dialog', { name: "Acknowledge on the interviewer's behalf?" });
      const confirm = within(dlg).getByRole('button', { name: 'Acknowledge' });
      expect(confirm).toBeDisabled();                                                                 // no reason, no action
      await userEvent.type(within(dlg).getByLabelText(/Why are you acknowledging/), '  Ivy phoned HR  ');
      expect(confirm).toBeEnabled();
      const before = calls.filter((x) => x.path === '/api/admin/dashboard').length;
      await userEvent.click(confirm);
      await waitFor(() => expect(screen.queryByRole('dialog', { name: "Acknowledge on the interviewer's behalf?" })).toBeNull());
      expect(calls.find((x) => x.method === 'POST')!.body).toEqual({ note: 'Ivy phoned HR' });
      await waitFor(() => expect(calls.filter((x) => x.path === '/api/admin/dashboard').length).toBeGreaterThan(before)); // snapshots reloaded
    });

    it('is only offered while the alert is open', async () => {
      const c = card({ id: 'iv-ok', candidateName: 'Neha Rao', status: 'OVERTIME', alert: { ...openAlert, status: 'ACKNOWLEDGED' } });
      withDetail(c);
      page('/admin?iv=iv-ok');
      const drawer = await screen.findByRole('dialog', { name: 'Neha Rao' });
      await within(drawer).findByRole('button', { name: 'Force exit' });
      expect(within(drawer).queryByRole('button', { name: 'Acknowledge on behalf' })).toBeNull();
    });

    it('Force exit needs a reason, shows a server refusal inside the dialog and stays open', async () => {
      const c = asha();
      let attempt = 0;
      const calls = withDetail(c, {}, {
        'POST /api/admin/interviews/iv-asha/force-exit': () => (++attempt === 1 ? fail(409, 'CONFLICT', 'Someone else changed it.') : c),
      });
      page('/admin?iv=iv-asha');
      const drawer = await screen.findByRole('dialog', { name: 'Asha Verma' });
      await userEvent.click(await within(drawer).findByRole('button', { name: 'Force exit' }));
      const dlg = await screen.findByRole('dialog', { name: 'Close this interview?' });
      expect(within(dlg).getByRole('button', { name: 'Force exit' })).toBeDisabled();
      await userEvent.type(within(dlg).getByLabelText(/Why is it being closed/), 'Left at lunch');
      await userEvent.click(within(dlg).getByRole('button', { name: 'Force exit' }));
      expect(await within(dlg).findByText('Someone else changed it.')).toBeInTheDocument();
      expect(screen.getByRole('dialog', { name: 'Close this interview?' })).toBeInTheDocument();      // still open, nothing was assumed
      await userEvent.click(within(dlg).getByRole('button', { name: 'Force exit' }));
      await waitFor(() => expect(screen.queryByRole('dialog', { name: 'Close this interview?' })).toBeNull());
      expect(calls.filter((x) => x.method === 'POST').map((x) => x.body)).toEqual([{ note: 'Left at lunch' }, { note: 'Left at lunch' }]);
    });

    it('an exited interview offers no action at all', async () => {
      const c = card({ id: 'iv-gone', candidateName: 'Gone Guy', status: 'EXITED', exitedAt: '2026-12-14T12:00:00Z' });
      withDetail(c);
      page('/admin?iv=iv-gone');
      const drawer = await screen.findByRole('dialog', { name: 'Gone Guy' });
      await within(drawer).findByText('Candidate');
      expect(within(drawer).queryByRole('button', { name: 'Force exit' })).toBeNull();
      expect(within(drawer).queryByRole('button', { name: 'Acknowledge on behalf' })).toBeNull();
    });
  });
});

describe('Admin dashboard: live updates', () => {
  class FakeEventSource {
    static CLOSED = 2;
    static last: FakeEventSource | null = null;
    readyState = 1;
    listeners: Record<string, ((e: unknown) => void)[]> = {};
    onopen: (() => void) | null = null;
    onerror: (() => void) | null = null;
    constructor(public url: string) { FakeEventSource.last = this; }
    addEventListener(t: string, l: (e: unknown) => void) { (this.listeners[t] ??= []).push(l); }
    close() { /* nothing */ }
    emit(type: string, data: unknown) { act(() => { this.listeners[type]?.forEach((l) => l({ data: JSON.stringify(data), lastEventId: '1' })); }); }
  }

  it('a burst of events reloads the figures and the table once, shortly afterwards', async () => {
    globalThis.EventSource = FakeEventSource as unknown as typeof EventSource;
    document.cookie = 'XSRF-TOKEN=abc';
    const calls = mockFetch(base({ 'GET /api/admin/interviews': () => paged([card()]) }));
    const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    render(<QueryClientProvider client={qc}><MemoryRouter initialEntries={['/admin']}><LiveProvider><AdminDashboardPage /></LiveProvider></MemoryRouter></QueryClientProvider>);
    await screen.findByRole('table', { name: 'Interviews' });
    const figures = () => calls.filter((c) => c.path === '/api/admin/dashboard').length;
    const tables = () => interviewCalls(calls).length;
    const f0 = figures(), t0 = tables();
    const live = FakeEventSource.last!;
    live.emit('interview.created', { id: 'new', version: 1, serverNow: '2026-12-14T10:31:00Z' });
    live.emit('alert.opened', { id: 'new', version: 2, serverNow: '2026-12-14T10:31:01Z' });
    live.emit('interview.updated', { id: 'new', version: 3, serverNow: '2026-12-14T10:31:02Z' });
    await waitFor(() => expect(figures()).toBe(f0 + 1), { timeout: 3000 });
    await waitFor(() => expect(tables()).toBe(t0 + 1), { timeout: 3000 });
    await new Promise((r) => setTimeout(r, 700));
    expect(figures()).toBe(f0 + 1);                                                                    // coalesced, not one reload per event
  });
});
