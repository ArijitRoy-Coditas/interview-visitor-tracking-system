import { act, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router-dom';
import { LiveProvider } from '../../live/LiveContext';
import type { InterviewCard } from '../../types';
import GuardDashboardPage from './GuardDashboardPage';

const ring = vi.fn();
vi.mock('./alarm', () => ({ createAlarm: () => ({ ring, enable: vi.fn(async () => true), disable: vi.fn(), isEnabled: () => true }) }));

let version = 1;
function mk(over: Partial<InterviewCard> & { id: string; candidateName: string }): InterviewCard {
  return {
    ref: `IV-${over.id}`, position: 'QA Engineer', interviewerId: 'u1', interviewerName: 'P. Mehta', roomId: 'r1', roomName: 'Room 1A', status: 'IN_INTERVIEW',
    allottedMinutes: 60, extensionsUsed: 0, maxExtensions: 2, currentCycleNo: 0, deadlineAt: '2099-01-01T10:00:00Z', checkedInAt: '2026-01-01T09:00:00Z',
    startedAt: null, overtimeStartedAt: null, terminatedAt: null, exitedAt: null, exitType: null, exitTimeBackdated: false, leftFlag: false,
    canExtend: false, extendBlockedReason: 'An extension is possible only after the allotted time is over.', alert: null, photoUrl: `/api/interviews/${over.id}/photo`,
    serverNow: '2026-01-01T09:30:00Z', version: version++, ...over,
  };
}

interface Call { method: string; url: string; body?: unknown }
let calls: Call[] = [];
type Handler = (call: Call) => Response | Promise<Response>;
const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status });

function mockServer(initial: InterviewCard[], handlers: Record<string, Handler> = {}) {
  calls = [];
  globalThis.fetch = vi.fn(async (url: string, init?: RequestInit) => {
    const call: Call = { method: init?.method ?? 'GET', url, body: init?.body ? JSON.parse(init.body as string) : undefined };
    calls.push(call);
    const h = handlers[`${call.method} ${url}`];
    if (h) return h(call);
    if (call.method === 'GET' && url === '/api/guard/interviews') return json(initial);
    if (url === '/api/settings/public') return json({ extensionMinutes: 15, maxExtensions: 2, companyTimezone: 'UTC', retentionDays: 90, defaultInterviewMinutes: 60 });
    return json({}, 404);
  }) as unknown as typeof fetch;
}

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

function renderPage() {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={qc}><MemoryRouter><LiveProvider><GuardDashboardPage /></LiveProvider></MemoryRouter></QueryClientProvider>);
}

const names = () => screen.getAllByRole('heading', { level: 2 }).map((h) => h.textContent); // h1 page title, then one h2 per card (Lighthouse heading-order)

beforeEach(() => {
  document.cookie = 'XSRF-TOKEN=abc';
  ring.mockClear();
  globalThis.EventSource = FakeEventSource as unknown as typeof EventSource;
});

const ackAlert = { id: 'a1', status: 'ACKNOWLEDGED', openedAt: '', remindersSent: 1, maxReminders: 5, escalatedAt: null, exhaustedAt: null, acknowledgedAt: '', ackMethod: 'EMAIL_LINK', emailFailed: false } as InterviewCard['alert'];
const openAlert = { ...ackAlert, status: 'OPEN', acknowledgedAt: null, ackMethod: null } as InterviewCard['alert'];

describe('GuardDashboardPage list', () => {
  it('shows most urgent first, hides EXITED cards, and counts Inside / Overtime / Terminated', async () => {
    mockServer([
      mk({ id: 'a', candidateName: 'Neha Rao', deadlineAt: '2099-01-01T12:00:00Z' }),
      mk({ id: 'b', candidateName: 'Gone Guy', status: 'EXITED', exitedAt: '2026-01-01T09:00:00Z' }),
      mk({ id: 'c', candidateName: 'Rahul Shah', status: 'OVERTIME', deadlineAt: '2026-01-01T09:00:00Z', alert: openAlert }),
      mk({ id: 'd', candidateName: 'Asha Verma', status: 'TERMINATED', deadlineAt: '2026-01-01T08:00:00Z' }),
      mk({ id: 'e', candidateName: 'Ravi Kumar', deadlineAt: '2099-01-01T10:00:00Z' }),
    ]);
    renderPage();
    await screen.findByText('Neha Rao');
    expect(names()).toEqual(['Asha Verma', 'Rahul Shah', 'Ravi Kumar', 'Neha Rao']);
    expect(screen.queryByText('Gone Guy')).toBeNull();
    const counters = within(screen.getByRole('group', { name: 'Live counters' }));
    expect(counters.getByText('Inside').previousSibling).toHaveTextContent('4');
    expect(counters.getByText('Overtime').previousSibling).toHaveTextContent('1');
    expect(counters.getByText('Terminated').previousSibling).toHaveTextContent('1');
    expect(screen.getByRole('link', { name: /New check-in/ })).toHaveAttribute('href', '/guard/check-in');
    expect(screen.getByAltText('Photo of Neha Rao')).toHaveAttribute('src', '/api/interviews/a/photo');
  });

  it('the screen-reader-only "Open details" label really is 1 px (width: 1 in sx means 100%, which made the page scroll sideways on a portrait tablet)', async () => {
    mockServer([mk({ id: 'a', candidateName: 'Neha Rao' })]);
    renderPage();
    const hidden = await screen.findByText('Open details');
    expect(hidden).toHaveStyle({ width: '1px', height: '1px', position: 'absolute', overflow: 'hidden' });
  });

  it('shows the empty state', async () => {
    mockServer([]);
    renderPage();
    expect(await screen.findByText('Nobody is inside right now')).toBeInTheDocument();
  });

  it('shows an error with a retry when the snapshot cannot be loaded', async () => {
    mockServer([], { 'GET /api/guard/interviews': () => json({ code: 'BOOM', message: 'Server exploded' }, 500) });
    renderPage();
    expect(await screen.findByRole('alert')).toHaveTextContent(/Could not load.*Server exploded/);
    expect(screen.getByRole('button', { name: 'Retry' })).toBeInTheDocument();
  });

  it('opens a detail drawer (no phone/email) with the timeline', async () => {
    mockServer([mk({ id: 'a', candidateName: 'Neha Rao', extensionsUsed: 1 })], {
      'GET /api/interviews/a/timeline': () => json([{ at: '2026-01-01T09:00:00Z', time: '01 Jan 09:00:00', action: 'CHECKED_IN', actor: 'Guard', text: 'Checked in at the gate by Guard' }]),
    });
    renderPage();
    await userEvent.click(await screen.findByRole('button', { name: /Neha Rao/ }));
    const drawer = await screen.findByRole('dialog');
    expect(within(drawer).getByText('IV-a')).toBeInTheDocument();
    expect(within(drawer).getByText('1 of 2 used')).toBeInTheDocument();
    expect(await within(drawer).findByText(/Checked in at the gate by Guard/)).toBeInTheDocument();
    expect(within(drawer).queryByText(/@|phone/i)).toBeNull();
  });
});

describe('Extend', () => {
  it('is disabled when not allowed and shows the reason as visible text', async () => {
    mockServer([mk({ id: 'c', candidateName: 'Rahul Shah', status: 'OVERTIME', alert: openAlert, extendBlockedReason: 'Waiting for the interviewer to acknowledge the alert.' })]);
    renderPage();
    const btn = await screen.findByRole('button', { name: /Extend \+15 min \(0 of 2 used\)/ });
    expect(btn).toBeDisabled();
    expect(screen.getByText('Waiting for the interviewer to acknowledge the alert.')).toBeVisible();
    expect(btn).toHaveAccessibleDescription('Waiting for the interviewer to acknowledge the alert.');
  });

  it('when allowed sends expectedExtensionsUsed, waits for the server (spinner, no optimistic update) and then shows the new state', async () => {
    const before = mk({ id: 'c', candidateName: 'Rahul Shah', status: 'OVERTIME', alert: ackAlert, canExtend: true, extendBlockedReason: null, extensionsUsed: 1 });
    let release!: (r: Response) => void;
    mockServer([before], { 'POST /api/interviews/c/extend': () => new Promise<Response>((r) => { release = r; }) });
    renderPage();
    const btn = await screen.findByRole('button', { name: 'Extend +15 min (1 of 2 used)' });
    expect(btn).toBeEnabled();
    await userEvent.click(btn);

    await waitFor(() => expect(calls.some((c) => c.method === 'POST')).toBe(true));
    expect(calls.find((c) => c.method === 'POST')).toMatchObject({ url: '/api/interviews/c/extend', body: { expectedExtensionsUsed: 1 } });
    await waitFor(() => expect(screen.getByRole('button', { name: /Extend/ })).toBeDisabled());
    expect(within(screen.getByRole('button', { name: /Extend/ })).getByRole('progressbar', { hidden: true })).toBeInTheDocument();
    expect(screen.queryByText('Extended 2/2')).toBeNull(); // not optimistic

    release(json({ ...before, status: 'EXTENDED', extensionsUsed: 2, canExtend: false, extendBlockedReason: 'No extensions are left.', version: 999 }));
    expect(await screen.findByText('Extended 2/2')).toBeInTheDocument();
  });

  it('a 409 shows the server message and refreshes the snapshot', async () => {
    const c = mk({ id: 'c', candidateName: 'Rahul Shah', status: 'OVERTIME', alert: ackAlert, canExtend: true, extendBlockedReason: null });
    mockServer([c], { 'POST /api/interviews/c/extend': () => json({ status: 409, code: 'EXTEND_NOT_ALLOWED', message: 'The interviewer has not acknowledged the overtime alert yet.' }, 409) });
    renderPage();
    await userEvent.click(await screen.findByRole('button', { name: /^Extend/ }));
    expect(await screen.findByText('The interviewer has not acknowledged the overtime alert yet.')).toBeInTheDocument();
    await waitFor(() => expect(calls.filter((x) => x.method === 'GET' && x.url === '/api/guard/interviews').length).toBeGreaterThanOrEqual(2));
  });
});

describe('Mark Exit', () => {
  it('needs a confirmation tap, then posts and removes the card', async () => {
    const a = mk({ id: 'a', candidateName: 'Neha Rao' });
    mockServer([a, mk({ id: 'b', candidateName: 'Ravi Kumar', deadlineAt: '2099-02-01T10:00:00Z' })], {
      'POST /api/interviews/a/exit': () => json({ ...a, status: 'EXITED', exitedAt: '2026-01-01T09:40:00Z', version: 500 }),
    });
    renderPage();
    const card = (await screen.findByText('Neha Rao')).closest('article') as HTMLElement;
    await userEvent.click(within(card).getByRole('button', { name: 'Mark Exit' }));

    const dialog = await screen.findByRole('dialog', { name: 'Mark Neha Rao as exited?' });
    expect(calls.some((c) => c.method === 'POST')).toBe(false); // nothing sent yet

    await userEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(calls.some((c) => c.method === 'POST')).toBe(false);

    await userEvent.click(within(card).getByRole('button', { name: 'Mark Exit' }));
    await userEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Mark exited' }));
    await waitFor(() => expect(screen.queryByText('Neha Rao')).toBeNull());
    expect(calls.filter((c) => c.method === 'POST')).toHaveLength(1);
    expect(screen.getByText('Ravi Kumar')).toBeInTheDocument();
  });
});

describe('Terminated alert', () => {
  it('shows a sticky assertive banner for every terminated candidate until they are marked exited', async () => {
    const t = mk({ id: 't', candidateName: 'Asha Verma', roomName: 'Room 3B', status: 'TERMINATED', deadlineAt: '2026-01-01T08:00:00Z' });
    mockServer([t], { 'POST /api/interviews/t/exit': () => json({ ...t, status: 'EXITED', version: 700 }) });
    renderPage();
    const banner = await screen.findByTestId('terminated-banner');
    expect(banner).toHaveAttribute('role', 'alert');
    expect(banner).toHaveAttribute('aria-live', 'assertive');
    expect(banner).toHaveTextContent('Asha Verma (Room 3B): candidate must leave now');

    // still there after a re-render / refetch
    await userEvent.click(screen.getByRole('button', { name: 'Mark Exit' }));
    await userEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Mark exited' }));
    await waitFor(() => expect(screen.queryByTestId('terminated-banner')).toBeNull());
  });

  it('a live update that terminates a candidate raises the banner and rings once (event + card appearance de-duplicated)', async () => {
    const c = mk({ id: 'c', candidateName: 'Rahul Shah', status: 'OVERTIME', alert: openAlert, deadlineAt: '2026-01-01T09:00:00Z' });
    mockServer([c]);
    renderPage();
    await screen.findByText('Rahul Shah');
    expect(screen.queryByTestId('terminated-banner')).toBeNull();
    expect(ring).not.toHaveBeenCalled();

    const es = FakeEventSource.last!;
    const terminated = { ...c, status: 'TERMINATED', terminatedAt: '2026-01-01T09:30:00Z', version: c.version + 5 };
    es.emit('interview.terminated', terminated);
    expect(await screen.findByTestId('terminated-banner')).toHaveTextContent('Rahul Shah (Room 1A): candidate must leave now');
    await waitFor(() => expect(ring).toHaveBeenCalledTimes(1));
    // a later reminder-type update for the same interview does not ring again
    es.emit('interview.updated', { ...terminated, version: terminated.version + 1 });
    expect(ring).toHaveBeenCalledTimes(1);
  });

  it('an EXITED live update removes the card and the banner', async () => {
    const t = mk({ id: 't', candidateName: 'Asha Verma', status: 'TERMINATED' });
    mockServer([t]);
    renderPage();
    await screen.findByTestId('terminated-banner');
    FakeEventSource.last!.emit('interview.exited', { ...t, status: 'EXITED', version: t.version + 1 });
    await waitFor(() => expect(screen.queryByTestId('terminated-banner')).toBeNull());
    expect(screen.queryByText('Asha Verma')).toBeNull();
  });
});
