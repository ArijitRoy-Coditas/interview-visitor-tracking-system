import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { useLocation } from 'react-router-dom';
import { fail, mockFetch, renderAdmin, type Call } from '../adminTestUtils';
import ReportsPage from './ReportsPage';
import type { Breakdown, ResponseTimes, Stats, Summary, TimeSeries } from './reportTypes';

function Where() { const l = useLocation(); return <output data-testid="where">{l.search}</output>; }
const search = () => screen.getByTestId('where').textContent ?? '';
const page = (route = '/admin/reports') => renderAdmin(<><ReportsPage /><Where /></>, route);

const stats = (o: Partial<Stats> = {}): Stats => ({
  interviews: 10, open: 1, exited: 9, normalExits: 6, excluded: 3, avgDurationSeconds: 2600, medianDurationSeconds: 2400, p90DurationSeconds: 3900,
  overtime: 4, overtimePct: 40, terminated: 2, terminatedPct: 20, alerts: 5, acknowledged: 3, unanswered: 2, escalations: 2, avgAckSeconds: 340, ...o,
});
const range = { from: '2026-03-10', to: '2026-03-10', timeZone: 'Asia/Kolkata', days: 1 };
const peak = Array.from({ length: 24 }, (_, h) => (h === 10 ? 3 : 0));
const summary = (o: Partial<Summary> = {}): Summary => ({ range, stats: stats(), extensionUsage: [{ extensions: 0, interviews: 6 }, { extensions: 1, interviews: 2 }, { extensions: 2, interviews: 2 }], peakHours: peak, ...o });
const byDay: TimeSeries = { range, points: [{ date: '2026-03-09', stats: stats({ interviews: 2, overtime: 1 }) }, { date: '2026-03-10', stats: stats() }] };
const interviewers: Breakdown = { range, dimension: 'interviewer', rows: [{ id: 'u1', label: 'Ivy Interviewer', stats: stats({ interviews: 6 }) }, { id: 'u2', label: 'Oscar Other', stats: stats({ interviews: 4, avgDurationSeconds: undefined, avgAckSeconds: undefined }) }] };
const rooms: Breakdown = { range, dimension: 'room', rows: [{ id: 'r1', label: 'Room A', stats: stats({ interviews: 6 }) }] };
const response: ResponseTimes = { range, alerts: 5, acknowledged: 3, unanswered: 2, escalations: 2, avgSeconds: 340, medianSeconds: 300, p90Seconds: 540, byEmailLink: 1, byDashboard: 1, byAdminOnBehalf: 1 };

function base(extra: Record<string, (c: Call) => unknown> = {}) {
  return {
    'GET /api/settings/public': () => ({ companyTimezone: 'Asia/Kolkata' }),
    'GET /api/admin/users': () => [{ id: 'u1', name: 'Ivy Interviewer', role: 'INTERVIEWER', active: true }, { id: 'u2', name: 'Oscar Other', role: 'INTERVIEWER', active: false }],
    'GET /api/admin/rooms': () => [{ id: 'r1', name: 'Room A', active: true }],
    'GET /api/admin/reports/summary': () => summary(),
    'GET /api/admin/reports/by-day': () => byDay,
    'GET /api/admin/reports/by-interviewer': () => interviewers,
    'GET /api/admin/reports/by-room': () => rooms,
    'GET /api/admin/reports/response-times': () => response,
    ...extra,
  };
}
const reportCalls = (calls: Call[]) => calls.filter((c) => c.path.startsWith('/api/admin/reports/'));

describe('ReportsPage', () => {
  it('shows the range, time zone and the summary figures with their breakdown', async () => {
    mockFetch(base());
    page('/admin/reports?from=2026-03-10&to=2026-03-10');
    const tiles = await screen.findByRole('list', { name: 'Summary' });
    expect(within(tiles).getByLabelText('Interviews: 10')).toBeInTheDocument();
    expect(within(tiles).getByLabelText('Average interview duration: 43.3 min')).toBeInTheDocument();
    expect(within(tiles).getByText(/Median 40.0 min · 90th percentile 65.0 min/)).toBeInTheDocument();
    expect(within(tiles).getByText(/From 6 normal exits; 3 left out/)).toBeInTheDocument();      // says how many were excluded
    expect(within(tiles).getByLabelText('Overtime: 4')).toBeInTheDocument();
    expect(within(tiles).getByText('40.0% of interviews')).toBeInTheDocument();
    expect(within(tiles).getByLabelText('Average acknowledgement time: 5 min 40 s')).toBeInTheDocument();
    expect(within(tiles).getByRole('link', { name: 'Open the review list' })).toHaveAttribute('href', '/admin?tab=review');
    expect(screen.getByTestId('report-scope')).toHaveTextContent('2026-03-10 to 2026-03-10 (1 day) · time zone Asia/Kolkata · no other filters');
    // definitions are reachable by keyboard
    expect(screen.getAllByRole('button', { name: /^Definition of / }).length).toBeGreaterThanOrEqual(6);
    // the breakdown table and the response times
    const table = await screen.findByRole('table', { name: 'Interviews interviewer' });
    expect(within(table).getByText('Ivy Interviewer')).toBeInTheDocument();
    expect(within(table).getByText('Oscar Other')).toBeInTheDocument();
    expect(await screen.findByText('90th percentile')).toBeInTheDocument();
  });

  it('shows dashes, not zeros, when a range has no finished interviews', async () => {
    mockFetch(base({
      'GET /api/admin/reports/summary': () => summary({ stats: stats({ interviews: 0, open: 0, exited: 0, normalExits: 0, excluded: 0, avgDurationSeconds: undefined, medianDurationSeconds: undefined,
        p90DurationSeconds: undefined, overtime: 0, overtimePct: undefined, terminated: 0, terminatedPct: undefined, alerts: 0, acknowledged: 0, unanswered: 0, escalations: 0, avgAckSeconds: undefined }), peakHours: new Array(24).fill(0) }),
      'GET /api/admin/reports/response-times': () => ({ ...response, alerts: 0, avgSeconds: undefined }),
      'GET /api/admin/reports/by-interviewer': () => ({ ...interviewers, rows: [] }),
    }));
    page('/admin/reports?from=2026-03-10&to=2026-03-10');
    const tiles = await screen.findByRole('list', { name: 'Summary' });
    expect(within(tiles).getByLabelText('Average interview duration: no data')).toHaveTextContent('—');
    expect(within(tiles).getByLabelText('Average acknowledgement time: no data')).toHaveTextContent('—');
    expect(within(tiles).getByText('No finished interviews in this range.')).toBeInTheDocument();
    expect(await screen.findByText('No overtime alerts in this range.')).toBeInTheDocument();
    expect(await screen.findByText('No interviews in this range.', { selector: 'div.MuiAlert-message' })).toBeInTheDocument();
  });

  it('defaults to the last 30 days in the company zone and sends every filter to every report', async () => {
    const calls = mockFetch(base());
    page('/admin/reports?interviewerId=u1&roomId=r1&status=EXITED&position=qa&from=2026-03-01&to=2026-03-31');
    await screen.findByRole('list', { name: 'Summary' });
    await waitFor(() => expect(reportCalls(calls).map((c) => c.path).sort()).toEqual(
      ['/api/admin/reports/by-day', '/api/admin/reports/by-interviewer', '/api/admin/reports/response-times', '/api/admin/reports/summary']));
    for (const c of reportCalls(calls)) {
      const q = new URLSearchParams(c.url.split('?')[1]);
      expect(Object.fromEntries(q)).toEqual({ from: '2026-03-01', to: '2026-03-31', interviewerId: 'u1', roomId: 'r1', status: 'EXITED', position: 'qa' });
    }
  });

  it('asks for the default range when the URL has none', async () => {
    const calls = mockFetch(base());
    page();
    await screen.findByRole('list', { name: 'Summary' });
    const q = new URLSearchParams(reportCalls(calls)[0].url.split('?')[1]);
    expect(q.get('from')).toMatch(/^\d{4}-\d{2}-\d{2}$/);
    expect(q.get('to')! >= q.get('from')!).toBe(true);
    expect((Date.parse(q.get('to')!) - Date.parse(q.get('from')!)) / 86_400_000).toBe(29);
  });

  it('writes filter changes to the URL and reloads', async () => {
    const calls = mockFetch(base());
    const user = userEvent.setup();
    page('/admin/reports?from=2026-03-10&to=2026-03-10');
    await screen.findByRole('list', { name: 'Summary' });
    await user.click(screen.getByLabelText('Room'));
    await user.click(await screen.findByRole('option', { name: 'Room A' }));
    expect(search()).toContain('roomId=r1');
    await waitFor(() => expect(reportCalls(calls).some((c) => c.url.includes('roomId=r1'))).toBe(true));
    await user.click(screen.getByRole('tab', { name: 'By room' }));
    expect(search()).toContain('by=room');
    expect(await screen.findByRole('table', { name: 'Interviews room' })).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Reset to the last 30 days' }));
    expect(search()).toBe('');
  });

  it('does not call the server for a bad range and says why', async () => {
    const calls = mockFetch(base());
    page('/admin/reports?from=2026-03-11&to=2026-03-10');
    expect(await screen.findByText('The "from" date must not be after the "to" date.')).toBeInTheDocument();
    expect(screen.getByTestId('report-scope')).toHaveTextContent('Fix the date range');
    expect(reportCalls(calls)).toHaveLength(0);
    expect(screen.getByRole('button', { name: 'Download CSV' })).toBeDisabled();
  });

  it('hides the previous report as soon as the range becomes invalid (no stale numbers next to an error)', async () => {
    mockFetch(base());
    page('/admin/reports?from=2026-03-10&to=2026-03-10');
    await screen.findByRole('list', { name: 'Summary' });
    fireEvent.change(screen.getByLabelText('To date'), { target: { value: '2026-03-01' } }); // (a date input cannot be typed into character by character)
    expect(await screen.findByText('The "from" date must not be after the "to" date.')).toBeInTheDocument();
    expect(screen.queryByRole('list', { name: 'Summary' })).not.toBeInTheDocument();
    expect(screen.queryByRole('table', { name: 'Interviews interviewer' })).not.toBeInTheDocument();
    expect(screen.queryByText('Alert response times')).not.toBeInTheDocument();
  });

  it('pushes the typed position to the URL after a pause, also when the same text is typed again after a reset', async () => {
    const calls = mockFetch(base());
    const user = userEvent.setup();
    page('/admin/reports?from=2026-03-10&to=2026-03-10');
    await screen.findByRole('list', { name: 'Summary' });
    await user.type(screen.getByLabelText('Position contains'), 'qa');
    expect(search()).not.toContain('position');                       // not on every keystroke
    await waitFor(() => expect(search()).toContain('position=qa'), { timeout: 2000 });
    await waitFor(() => expect(reportCalls(calls).some((c) => c.url.includes('position=qa'))).toBe(true));
    await user.click(screen.getByRole('button', { name: 'Reset to the last 30 days' }));
    expect(search()).toBe('');
    expect(screen.getByLabelText('Position contains')).toHaveValue('');
    await user.type(screen.getByLabelText('Position contains'), 'qa');   // immediately, inside the old pause
    await waitFor(() => expect(search()).toContain('position=qa'), { timeout: 2000 });
  });

  it('shows a server error with a retry', async () => {
    let n = 0;
    mockFetch(base({ 'GET /api/admin/reports/summary': () => (n++ === 0 ? fail(500, 'ERROR', 'Something broke.') : summary()) }));
    const user = userEvent.setup();
    page('/admin/reports?from=2026-03-10&to=2026-03-10');
    expect(await screen.findByRole('alert')).toHaveTextContent(/broke/i);
    await user.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByRole('list', { name: 'Summary' })).toBeInTheDocument();
  });

  it('gives the chart data as a table', async () => {
    mockFetch(base());
    const user = userEvent.setup();
    page('/admin/reports?from=2026-03-09&to=2026-03-10');
    await screen.findByRole('img', { name: /Interviews and overtime per day/ });
    await user.click(await screen.findByText('Show as table'));
    const table = screen.getByRole('table', { name: 'Interviews per day' });
    expect(within(table).getByText('2026-03-09')).toBeInTheDocument();
  });
});

describe('ReportsPage export', () => {
  let click: ReturnType<typeof vi.fn>;
  beforeEach(() => {
    URL.createObjectURL = vi.fn(() => 'blob:x');
    URL.revokeObjectURL = vi.fn();
    click = vi.fn();
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(click as unknown as () => void);
  });
  afterEach(() => { vi.restoreAllMocks(); });

  /** mockFetch for everything, but the export endpoint answers like a file download (or like the given error). */
  function withExport(reply: () => Response, extra: Record<string, (c: Call) => unknown> = {}) {
    const calls = mockFetch(base(extra));
    const json = globalThis.fetch;
    globalThis.fetch = vi.fn(async (url: string, init?: RequestInit) => {
      if (String(url).startsWith('/api/admin/exports/interviews')) { calls.push({ method: 'GET', url: String(url), path: String(url).split('?')[0], body: undefined }); return reply(); }
      return (json as typeof fetch)(url, init);
    }) as unknown as typeof fetch;
    return calls;
  }
  const file = (name: string, rows = '10') => () => new Response('x', { status: 200, headers: { 'Content-Disposition': `attachment; filename="${name}"`, 'X-Export-Rows': rows } });

  it('downloads a CSV with the current filters and no contact details by default', async () => {
    const calls = withExport(file('interviews_2026-03-10_to_2026-03-10.csv'));
    const user = userEvent.setup();
    page('/admin/reports?from=2026-03-10&to=2026-03-10&roomId=r1');
    await user.click(await screen.findByRole('button', { name: 'Download CSV' }));
    expect(await screen.findByText(/CSV file was downloaded \(10 rows\)/)).toBeInTheDocument();
    const exp = calls.find((c) => c.path === '/api/admin/exports/interviews')!;
    expect(Object.fromEntries(new URLSearchParams(exp.url.split('?')[1]))).toEqual({ from: '2026-03-10', to: '2026-03-10', roomId: 'r1', format: 'csv', includeContact: 'false' });
    expect(click).toHaveBeenCalledTimes(1);
  });

  it('asks for Excel and for contact details only when ticked, and says that it is audited', async () => {
    const calls = withExport(file('interviews.xlsx'));
    const user = userEvent.setup();
    page('/admin/reports?from=2026-03-10&to=2026-03-10');
    const box = await screen.findByRole('checkbox', { name: /Include candidate phone and email \(this is recorded in the audit log\)/ });
    expect(box).not.toBeChecked();
    await user.click(box);
    await user.click(screen.getByRole('button', { name: 'Download Excel' }));
    expect(await screen.findByText(/Excel file was downloaded/)).toBeInTheDocument();
    const q = new URLSearchParams(calls.find((c) => c.path === '/api/admin/exports/interviews')!.url.split('?')[1]);
    expect(q.get('format')).toBe('xlsx');
    expect(q.get('includeContact')).toBe('true');
  });

  it('shows the server refusal as a message and downloads nothing', async () => {
    withExport(() => new Response(JSON.stringify({ status: 413, code: 'EXPORT_TOO_LARGE', message: 'This export would have 60000 rows; the limit is 50000. Narrow the date range.' }), { status: 413 }));
    const user = userEvent.setup();
    page('/admin/reports?from=2026-03-10&to=2026-03-10');
    await user.click(await screen.findByRole('button', { name: 'Download CSV' }));
    expect(await screen.findByText(/would have 60000 rows/)).toBeInTheDocument();
    expect(click).not.toHaveBeenCalled();
  });

  it('disables the buttons up front when the range has more rows than an export may hold', async () => {
    withExport(file('x.csv'), { 'GET /api/admin/reports/summary': () => summary({ stats: stats({ interviews: 50001 }) }) });
    page('/admin/reports?from=2026-01-01&to=2026-12-31');
    expect(await screen.findByText(/limited to 50,000 rows/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Download CSV' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Download Excel' })).toBeDisabled();
  });
});
