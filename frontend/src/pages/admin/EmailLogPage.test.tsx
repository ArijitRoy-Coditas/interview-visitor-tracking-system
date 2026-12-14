import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import EmailLogPage from './EmailLogPage';
import { fail, mockFetch, renderAdmin } from './adminTestUtils';

const row = (o: object) => ({
  id: 'e1', type: 'OVERTIME_ALERT', status: 'FAILED', to: 'ivan@x.io', subject: 'Overtime: Asha Verma', attempts: 3, createdAt: '2026-05-01T10:00:00Z', sentAt: null,
  lastError: '550 mailbox unavailable', interviewId: 'iv1', interviewRef: 'IV-2026-0007', ...o,
});
const stats = () => ({ PENDING: 1, SENDING: 0, SENT: 40, FAILED: 2, SUPERSEDED: 3 });
const detail = () => ({
  ...row({}), cc: 'boss@x.io', bodyText: 'Dear Ivan,\nAsha is over time.', providerMessageId: null,
  attemptLog: [
    { at: '2026-05-01T10:00:05Z', outcome: 'TEMP_FAIL', code: '421', text: 'try later', ms: 120 },
    { at: '2026-05-01T10:01:05Z', outcome: 'PERM_FAIL', code: '550', text: 'no such user', ms: 80 },
  ],
});

const base = () => ({
  'GET /api/admin/emails': () => ({ items: [row({}), row({ id: 'e2', status: 'SENT', lastError: null, interviewRef: null, to: 'x@y.io', subject: 'Welcome' })], total: 2, page: 0, size: 25 }),
  'GET /api/admin/emails/stats': stats,
  'GET /api/admin/emails/e1': detail,
});

describe('EmailLogPage', () => {
  it('shows the stats strip with FAILED highlighted and the rows with status text', async () => {
    mockFetch(base());
    renderAdmin(<EmailLogPage />);
    expect(await screen.findByLabelText('2 Failed')).toBeInTheDocument();
    expect(screen.getByLabelText('40 Sent')).toBeInTheDocument();
    expect(await screen.findByText('Overtime: Asha Verma')).toBeInTheDocument();
    expect(screen.getByText('550 mailbox unavailable')).toBeInTheDocument();
    const link = screen.getByRole('link', { name: 'IV-2026-0007' });
    expect(link).toHaveAttribute('href', '/admin/audit?ref=IV-2026-0007');
  });

  it('a link with ?status=FAILED opens with that filter applied; an unknown status is ignored', async () => {
    const calls = mockFetch(base());
    const first = renderAdmin(<EmailLogPage />, '/admin/emails?status=FAILED');
    await screen.findByText('ivan@x.io');
    expect(calls.some((c) => c.url === '/api/admin/emails?page=0&size=25&status=FAILED')).toBe(true);
    first.unmount();
    const calls2 = mockFetch(base());
    renderAdmin(<EmailLogPage />, '/admin/emails?status=DROP%20TABLE');
    await screen.findByText('ivan@x.io');
    expect(calls2.some((c) => c.url === '/api/admin/emails?page=0&size=25')).toBe(true);
  });

  it('status, type and text filters are sent as query parameters', async () => {
    const calls = mockFetch(base());
    renderAdmin(<EmailLogPage />);
    await screen.findByText('Welcome');
    await userEvent.click(screen.getByRole('combobox', { name: 'Status' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Failed' }));
    await userEvent.click(screen.getByRole('combobox', { name: 'Type' }));
    await userEvent.click(await screen.findByRole('option', { name: 'ESCALATION' }));
    await userEvent.type(screen.getByLabelText('Search recipient or subject'), 'ivan');
    await waitFor(() => expect(calls.some((c) => c.url === '/api/admin/emails?page=0&size=25&status=FAILED&type=ESCALATION&q=ivan')).toBe(true));
  });

  it('reads an interviewId filter from the URL', async () => {
    const calls = mockFetch(base());
    renderAdmin(<EmailLogPage />, '/admin/emails?interviewId=iv1');
    await screen.findByText('Welcome');
    expect(calls.some((c) => c.url.includes('interviewId=iv1'))).toBe(true);
  });

  it('clicking a row opens the detail with body and every attempt', async () => {
    mockFetch(base());
    renderAdmin(<EmailLogPage />);
    await userEvent.click(await screen.findByText('Overtime: Asha Verma'));
    const dlg = await screen.findByRole('dialog', { name: 'Email details' });
    const body = await within(dlg).findByLabelText('Email body');
    expect(body.tagName).toBe('PRE');
    expect(body).toHaveTextContent('Asha is over time.');
    const table = within(dlg).getByRole('table', { name: 'Delivery attempts' });
    expect(within(table).getByText('Temporary failure')).toBeInTheDocument();
    expect(within(table).getByText('Permanent failure')).toBeInTheDocument();
    expect(within(table).getByText('no such user')).toBeInTheDocument();
    expect(within(dlg).getByText(/550 mailbox unavailable/)).toBeInTheDocument();
  });

  it('Resend asks for confirmation, then POSTs and refreshes', async () => {
    const calls = mockFetch({ ...base(), 'POST /api/admin/emails/e1/resend': () => ({ id: 'e9' }) });
    renderAdmin(<EmailLogPage />);
    await userEvent.click(await screen.findByRole('button', { name: /View email to ivan@x.io/ }));
    await userEvent.click(await screen.findByRole('button', { name: 'Resend' }));
    expect(calls.some((c) => c.method === 'POST')).toBe(false);
    const confirm = await screen.findByRole('dialog', { name: 'Resend this email?' });
    const listCallsBefore = calls.filter((c) => c.path === '/api/admin/emails').length;
    await userEvent.click(within(confirm).getByRole('button', { name: 'Resend' }));
    expect(await screen.findByText(/queued for sending/)).toBeInTheDocument();
    expect(calls.filter((c) => c.method === 'POST').map((c) => c.path)).toEqual(['/api/admin/emails/e1/resend']);
    await waitFor(() => expect(calls.filter((c) => c.path === '/api/admin/emails').length).toBeGreaterThan(listCallsBefore));
  });

  it('shows the resend error inside the confirmation', async () => {
    mockFetch({ ...base(), 'POST /api/admin/emails/e1/resend': () => fail(404, 'NOT_FOUND', 'Email not found.') });
    renderAdmin(<EmailLogPage />);
    await userEvent.click(await screen.findByRole('button', { name: /View email to ivan@x.io/ }));
    await userEvent.click(await screen.findByRole('button', { name: 'Resend' }));
    const confirm = await screen.findByRole('dialog', { name: 'Resend this email?' });
    await userEvent.click(within(confirm).getByRole('button', { name: 'Resend' }));
    expect(await within(confirm).findByRole('alert')).toHaveTextContent('Email not found.');
  });

  it('shows empty and error states', async () => {
    mockFetch({ ...base(), 'GET /api/admin/emails': () => ({ items: [], total: 0, page: 0, size: 25 }) });
    const { unmount } = renderAdmin(<EmailLogPage />);
    expect(await screen.findByText('No emails match these filters.')).toBeInTheDocument();
    unmount();
    mockFetch({ ...base(), 'GET /api/admin/emails': () => fail(500, 'INTERNAL_ERROR', 'Server exploded.') });
    renderAdmin(<EmailLogPage />);
    expect(await screen.findByRole('alert')).toHaveTextContent('Server exploded.');
  });

  it('pages through results', async () => {
    const calls = mockFetch({ ...base(), 'GET /api/admin/emails': () => ({ items: [row({})], total: 60, page: 0, size: 25 }) });
    renderAdmin(<EmailLogPage />);
    await screen.findByText('1-25 of 60');
    await userEvent.click(screen.getByRole('button', { name: 'Next' }));
    await waitFor(() => expect(calls.some((c) => c.url.startsWith('/api/admin/emails?page=1&size=25'))).toBe(true));
  });

  it('an email blanked by the retention job explains itself and cannot be re-sent', async () => {
    mockFetch({ ...base(), 'GET /api/admin/emails/e1': () => ({ ...detail(), to: null, cc: null, subject: '(purged)', bodyText: null, lastError: null }) });
    renderAdmin(<EmailLogPage />);
    await userEvent.setup().click(await screen.findByText('Overtime: Asha Verma'));
    expect(await screen.findByText(/removed by the privacy retention rules/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Resend' })).toBeDisabled();
  });
});
