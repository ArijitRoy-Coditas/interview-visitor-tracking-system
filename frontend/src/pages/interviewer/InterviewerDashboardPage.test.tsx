import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router-dom';
import InterviewerDashboardPage from './InterviewerDashboardPage';
import { resetServerClock } from '../../live/serverClock';
import type { InterviewCard } from '../../types';

const FUTURE = new Date(Date.now() + 20 * 60_000).toISOString();
const PAST = new Date(Date.now() - 4 * 60_000).toISOString();

const card = (over: Partial<InterviewCard> = {}): InterviewCard => ({
  id: 'i1', ref: 'IV-1', candidateName: 'Asha Verma', position: 'Backend Engineer', interviewerId: 'u1', interviewerName: 'Priya',
  roomId: 'r1', roomName: 'Room 3B', status: 'IN_INTERVIEW', allottedMinutes: 45, extensionsUsed: 0, maxExtensions: 2, currentCycleNo: 1,
  deadlineAt: FUTURE, checkedInAt: '2026-12-14T09:00:00Z', startedAt: null, overtimeStartedAt: null, terminatedAt: null, exitedAt: null,
  exitType: null, exitTimeBackdated: false, leftFlag: false, canExtend: false, extendBlockedReason: null, alert: null,
  photoUrl: '/api/interviews/i1/photo', serverNow: new Date().toISOString(), version: 1, ...over,
});

const openAlert = (over: object = {}) => ({
  id: 'al1', status: 'OPEN' as const, openedAt: PAST, remindersSent: 2, maxReminders: 5, escalatedAt: null, exhaustedAt: null,
  acknowledgedAt: null, ackMethod: null, emailFailed: false, ...over,
});
const overdue = (id: string, name: string, over: Partial<InterviewCard> = {}) =>
  card({ id, ref: `IV-${id}`, candidateName: name, status: 'OVERTIME', deadlineAt: PAST, alert: openAlert(), ...over });

type Handler = (url: string, body: unknown) => { status?: number; body: unknown };
function mockFetch(handlers: Record<string, Handler>) {
  const calls: { method: string; url: string }[] = [];
  globalThis.fetch = vi.fn(async (url: string, init?: RequestInit) => {
    const method = init?.method ?? 'GET';
    calls.push({ method, url });
    const h = handlers[`${method} ${url}`] ?? Object.entries(handlers).find(([k]) => k.endsWith('*') && `${method} ${url}`.startsWith(k.slice(0, -1)))?.[1];
    if (!h) return new Response(JSON.stringify({ message: 'not found' }), { status: 404 });
    const r = h(url, init?.body);
    return new Response(JSON.stringify(r.body), { status: r.status ?? 200 });
  }) as unknown as typeof fetch;
  return calls;
}
const ACTIVE = 'GET /api/interviewer/interviews?scope=active';
const ok = (body: unknown): Handler => () => ({ body });

function renderPage() {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  render(<QueryClientProvider client={qc}><MemoryRouter><InterviewerDashboardPage /></MemoryRouter></QueryClientProvider>);
  return qc;
}

beforeEach(() => { document.cookie = 'XSRF-TOKEN=abc'; resetServerClock(); });

describe('InterviewerDashboardPage: pending acknowledgements', () => {
  it('shows pending cards first with an announcement, and the other candidates below', async () => {
    mockFetch({ [ACTIVE]: ok({ items: [card({ id: 'i2', candidateName: 'Ravi Kumar' }), overdue('i1', 'Asha Verma')], total: 2 }) });
    renderPage();
    expect(await screen.findByText('1 candidate is waiting for your acknowledgement')).toBeInTheDocument();
    const pending = screen.getByRole('region', { name: 'Pending acknowledgements' });
    expect(within(pending).getByText('Asha Verma')).toBeInTheDocument();
    expect(within(pending).queryByText('Ravi Kumar')).toBeNull();
    expect(within(pending).getByText(/Reminders sent: 2 of 5/)).toBeInTheDocument();
    expect(within(pending).getByText(/over/)).toBeInTheDocument();
    expect(within(pending).queryByText('HR has been told')).toBeNull();
    // pending section precedes the rest of the page
    const ravi = screen.getByText('Ravi Kumar');
    expect(pending.compareDocumentPosition(ravi) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(screen.queryByRole('button', { name: /Acknowledge all/ })).toBeNull();
  });

  it('says "HR has been told" when the alert was escalated', async () => {
    mockFetch({ [ACTIVE]: ok({ items: [overdue('i1', 'Asha Verma', { alert: openAlert({ escalatedAt: PAST, remindersSent: 3 }) })], total: 1 }) });
    renderPage();
    expect(await screen.findByText('HR has been told')).toBeInTheDocument();
  });

  it('Acknowledge POSTs the right URL, waits for the server and then the card leaves the section', async () => {
    let acked = false;
    const calls = mockFetch({
      [ACTIVE]: () => ({ body: { items: [acked ? card({ status: 'OVERTIME', deadlineAt: PAST, alert: openAlert({ status: 'ACKNOWLEDGED' }) }) : overdue('i1', 'Asha Verma')], total: 1 } }),
      'POST /api/interviews/i1/acknowledge': () => { acked = true; return { body: { result: 'ACKNOWLEDGED' } }; },
    });
    renderPage();
    const btn = await screen.findByRole('button', { name: 'Acknowledge Asha Verma' });
    expect(btn).toHaveTextContent('Acknowledge');
    await userEvent.click(btn);
    await waitFor(() => expect(screen.queryByRole('region', { name: 'Pending acknowledgements' })).toBeNull());
    expect(calls.filter((c) => c.method === 'POST').map((c) => c.url)).toEqual(['/api/interviews/i1/acknowledge']);
    expect(screen.getByText('Asha Verma')).toBeInTheDocument(); // still listed under my candidates
    expect(screen.getByText('You acknowledged this overtime.')).toBeInTheDocument();
  });

  it('shows a server error (409) in an alert and keeps the card', async () => {
    mockFetch({
      [ACTIVE]: ok({ items: [overdue('i1', 'Asha Verma')], total: 1 }),
      'POST /api/interviews/i1/acknowledge': () => ({ status: 409, body: { code: 'ALERT_OUTDATED', message: 'This alert is no longer current.' } }),
    });
    renderPage();
    await userEvent.click(await screen.findByRole('button', { name: 'Acknowledge Asha Verma' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Asha Verma: This alert is no longer current.');
    expect(screen.getByRole('button', { name: 'Acknowledge Asha Verma' })).toBeEnabled();
  });

  it('Acknowledge all goes one after another and reports the partial failure', async () => {
    const done = new Set<string>();
    const calls = mockFetch({
      [ACTIVE]: () => ({ body: { items: [overdue('a', 'Asha'), overdue('b', 'Ravi'), overdue('c', 'Meena')].filter((c) => !done.has(c.id)), total: 3 } }),
      'POST /api/interviews/a/acknowledge': () => { done.add('a'); return { body: { result: 'ACKNOWLEDGED' } }; },
      'POST /api/interviews/b/acknowledge': () => ({ status: 409, body: { code: 'TERMINATED', message: 'The interview was already terminated.' } }),
      'POST /api/interviews/c/acknowledge': () => { done.add('c'); return { body: { result: 'ACKNOWLEDGED' } }; },
    });
    renderPage();
    expect(await screen.findByText('3 candidates are waiting for your acknowledgement')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Acknowledge all (3)' }));
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('Acknowledged 2 of 3');
    expect(alert).toHaveTextContent('Ravi (The interview was already terminated.)');
    expect(calls.filter((c) => c.method === 'POST').map((c) => c.url)).toEqual([
      '/api/interviews/a/acknowledge', '/api/interviews/b/acknowledge', '/api/interviews/c/acknowledge']);
  });
});

describe('InterviewerDashboardPage: my candidates', () => {
  it('offers Start interview only for CHECKED_IN, and patches the card with the server answer', async () => {
    const calls = mockFetch({
      [ACTIVE]: ok({ items: [card({ id: 'x', candidateName: 'Newly Arrived', status: 'CHECKED_IN' }), card({ id: 'y', candidateName: 'Busy One', status: 'IN_INTERVIEW' })], total: 2 }),
      'POST /api/interviews/x/start': () => ({ body: card({ id: 'x', candidateName: 'Newly Arrived', status: 'IN_INTERVIEW', version: 2 }) }),
    });
    renderPage();
    const start = await screen.findByRole('button', { name: 'Start interview: Newly Arrived' });
    expect(screen.getAllByRole('button', { name: /Start interview/ })).toHaveLength(1);
    await userEvent.click(start);
    await waitFor(() => expect(screen.queryByRole('button', { name: /Start interview/ })).toBeNull());
    expect(calls.filter((c) => c.method === 'POST').map((c) => c.url)).toEqual(['/api/interviews/x/start']);
    expect(screen.getByText('Newly Arrived')).toBeInTheDocument();
  });

  it('shows photo with alt text, position, room and status', async () => {
    mockFetch({ [ACTIVE]: ok({ items: [card()], total: 1 }) });
    renderPage();
    const img = await screen.findByRole('img', { name: 'Photo of Asha Verma' });
    expect(img).toHaveAttribute('src', '/api/interviews/i1/photo');
    expect(screen.getByText('Backend Engineer')).toBeInTheDocument();
    expect(screen.getByText('Room: Room 3B')).toBeInTheDocument();
    expect(screen.getByText('IN INTERVIEW')).toBeInTheDocument();
  });

  it('"Candidate already left" needs a confirmation; cancel sends nothing, confirm POSTs and shows the chip', async () => {
    const calls = mockFetch({
      [ACTIVE]: ok({ items: [card()], total: 1 }),
      'POST /api/interviews/i1/left-flag': () => ({ body: card({ leftFlag: true, version: 2 }) }),
    });
    renderPage();
    const open = await screen.findByRole('button', { name: 'Candidate already left: Asha Verma' });
    await userEvent.click(open);
    const dialog = await screen.findByRole('dialog', { name: 'Tell the guard this candidate has already left?' });
    await userEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(calls.some((c) => c.method === 'POST')).toBe(false);

    await userEvent.click(screen.getByRole('button', { name: 'Candidate already left: Asha Verma' }));
    await userEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Yes, tell the guard' }));
    expect(await screen.findByText('You reported: left')).toBeInTheDocument();
    expect(calls.filter((c) => c.method === 'POST').map((c) => c.url)).toEqual(['/api/interviews/i1/left-flag']);
    expect(screen.queryByRole('button', { name: /Candidate already left/ })).toBeNull();
  });

  it('a card already flagged shows the chip and no button', async () => {
    mockFetch({ [ACTIVE]: ok({ items: [card({ leftFlag: true })], total: 1 }) });
    renderPage();
    expect(await screen.findByText('You reported: left')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Candidate already left/ })).toBeNull();
  });

  it('hides EXITED cards that a live event delivered before the snapshot reloaded', async () => {
    mockFetch({ [ACTIVE]: ok({ items: [card({ id: 'g', candidateName: 'Gone Already', status: 'EXITED' }), card({ id: 'h', candidateName: 'Still Here' })], total: 2 }) });
    renderPage();
    expect(await screen.findByText('Still Here')).toBeInTheDocument();
    expect(screen.queryByText('Gone Already')).toBeNull();
  });

  it('a TERMINATED candidate gets an unmistakable message', async () => {
    mockFetch({ [ACTIVE]: ok({ items: [card({ status: 'TERMINATED', deadlineAt: PAST })], total: 1 }) });
    renderPage();
    expect(await screen.findByRole('alert')).toHaveTextContent('Time is over — candidate must leave');
    expect(screen.queryByRole('region', { name: 'Pending acknowledgements' })).toBeNull();
  });

  it('empty state', async () => {
    mockFetch({ [ACTIVE]: ok({ items: [], total: 0 }) });
    renderPage();
    expect(await screen.findByText('No candidates assigned to you right now')).toBeInTheDocument();
  });

  it('load error is shown with a retry that works', async () => {
    let fail = true;
    mockFetch({ [ACTIVE]: () => (fail ? { status: 500, body: { message: 'Boom' } } : { body: { items: [card()], total: 1 } }) });
    renderPage();
    expect(await screen.findByText(/Could not load your candidates. Boom/)).toBeInTheDocument();
    fail = false;
    await userEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByText('Asha Verma')).toBeInTheDocument();
  });

  it('the active snapshot lives under a key starting with "live" and holds the array of cards (so SSE patches it)', async () => {
    mockFetch({ [ACTIVE]: ok({ items: [card()], total: 1 }) });
    const qc = renderPage();
    await screen.findByText('Asha Verma');
    const entry = qc.getQueryCache().getAll().find((q) => q.queryKey[0] === 'live');
    expect(Array.isArray(entry?.state.data)).toBe(true);
  });
});

describe('InterviewerDashboardPage: history', () => {
  const histRow = (n: number, over: Partial<InterviewCard> = {}) => card({
    id: `h${n}`, ref: `IV-H${n}`, candidateName: `Past ${n}`, status: 'EXITED', exitedAt: '2026-12-13T10:30:00Z', checkedInAt: '2026-12-13T09:00:00Z',
    exitType: 'NORMAL', extensionsUsed: 1, ...over,
  });

  it('lists exited interviews and applies date filters and paging to the query string', async () => {
    const page0 = Array.from({ length: 25 }, (_, i) => histRow(i));
    const calls = mockFetch({
      [ACTIVE]: ok({ items: [], total: 0 }),
      'GET /api/interviewer/interviews?scope=history&*': (url) => ({
        body: { items: url.includes('page=1') ? [histRow(99, { exitType: 'ADMIN_FORCED', exitTimeBackdated: true })] : page0, page: 0, size: 25 },
      }),
    });
    renderPage();
    await userEvent.click(await screen.findByRole('tab', { name: 'History' }));
    const table = await screen.findByRole('table', { name: 'Interview history' });
    expect(within(table).getByText('IV-H0')).toBeInTheDocument();
    expect(within(table).getAllByText('Normal exit').length).toBeGreaterThan(0);
    expect(within(table).getAllByText('1 h 30 min').length).toBeGreaterThan(0);
    expect(calls.map((c) => c.url)).toContain('/api/interviewer/interviews?scope=history&page=0&size=25');

    await userEvent.type(screen.getByLabelText('From'), '2026-12-01');
    await userEvent.type(screen.getByLabelText('To'), '2026-12-14');
    await waitFor(() => expect(calls.map((c) => c.url)).toContain('/api/interviewer/interviews?scope=history&page=0&size=25&from=2026-12-01&to=2026-12-14'));

    await userEvent.click(screen.getByRole('button', { name: 'Next page' }));
    await waitFor(() => expect(calls.map((c) => c.url)).toContain('/api/interviewer/interviews?scope=history&page=1&size=25&from=2026-12-01&to=2026-12-14'));
    expect(await screen.findByText('IV-H99')).toBeInTheDocument();
    expect(screen.getByText('Closed by admin')).toBeInTheDocument();
    expect(screen.getByText('Exit time corrected')).toBeInTheDocument();
    await waitFor(() => expect(screen.getByRole('button', { name: 'Next page' })).toBeDisabled()); // short page = last page
    expect(screen.getByRole('button', { name: 'Previous page' })).toBeEnabled();
  });

  it('history queries are not under the "live" key', async () => {
    mockFetch({ [ACTIVE]: ok({ items: [], total: 0 }), 'GET /api/interviewer/interviews?scope=history&*': ok({ items: [], page: 0, size: 25 }) });
    const qc = renderPage();
    await userEvent.click(await screen.findByRole('tab', { name: 'History' }));
    expect(await screen.findByText('No finished interviews in this period.')).toBeInTheDocument();
    const keys = qc.getQueryCache().getAll().map((q) => q.queryKey[0]);
    expect(keys).toContain('interviewer');
    expect(keys.filter((k) => k === 'live')).toHaveLength(1);
  });

  it('shows a server error for history', async () => {
    mockFetch({ [ACTIVE]: ok({ items: [], total: 0 }), 'GET /api/interviewer/interviews?scope=history&*': () => ({ status: 500, body: { message: 'Database down' } }) });
    renderPage();
    await userEvent.click(await screen.findByRole('tab', { name: 'History' }));
    expect(await screen.findByText(/Could not load your history. Database down/)).toBeInTheDocument();
  });
});
