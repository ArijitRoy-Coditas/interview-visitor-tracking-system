import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import AuditLogPage, { AUDIT_ACTIONS } from './AuditLogPage';
import { fail, mockFetch, renderAdmin } from './adminTestUtils';

const entry = (o: object) => ({
  id: 1, occurredAt: '2026-05-01T10:00:05Z', actorType: 'USER', actor: 'Ada Admin', actorRole: 'ADMIN', action: 'SETTING_CHANGED', entityType: 'setting', entityId: 'max_extensions',
  interviewId: null, interviewRef: null, details: '{"old":"2","new":"3"}', ip: '10.0.0.5', ...o,
});
const base = () => ({
  'GET /api/admin/audit': () => ({ items: [entry({}), entry({ id: 2, action: 'EXITED', actor: 'Gita Guard', actorRole: 'GUARD', interviewRef: 'IV-1', details: null, ip: null })], total: 2, page: 0, size: 50 }),
  'GET /api/admin/users': () => [{ id: 'u-ada', name: 'Ada Admin', role: 'ADMIN' }, { id: 'u-gita', name: 'Gita Guard', role: 'GUARD' }],
});

describe('AuditLogPage', () => {
  it('renders readable rows: actor with role, action, entity, ref link, ip, and expandable pretty details', async () => {
    mockFetch(base());
    renderAdmin(<AuditLogPage />);
    expect(await screen.findByText('SETTING_CHANGED')).toBeInTheDocument();
    expect(screen.getByText('Ada Admin')).toBeInTheDocument();
    expect(screen.getByText('ADMIN')).toBeInTheDocument();
    expect(screen.getAllByText('setting max_extensions').length).toBeGreaterThan(0);
    expect(screen.getByText('10.0.0.5')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'IV-1' })).toHaveAttribute('href', '/admin/audit?ref=IV-1');
    expect(screen.queryByText(/"old"/)).toBeNull();
    const toggle = screen.getByRole('button', { name: 'Show details for SETTING_CHANGED #1' });
    expect(toggle).toHaveAttribute('aria-expanded', 'false');
    await userEvent.click(toggle);
    const pre = await screen.findByLabelText('Details of SETTING_CHANGED #1');
    expect(pre.textContent).toBe(JSON.stringify({ old: '2', new: '3' }, null, 2));
    expect(screen.queryByRole('button', { name: /details for EXITED/ })).toBeNull(); // no details -> nothing to expand
  });

  it('filters build the query string and the export link carries the SAME filters', async () => {
    const calls = mockFetch(base());
    renderAdmin(<AuditLogPage />);
    await screen.findByText('SETTING_CHANGED');
    expect(screen.getByRole('link', { name: 'Export CSV' })).toHaveAttribute('href', '/api/admin/audit/export');

    await userEvent.type(screen.getByLabelText('From date'), '2026-05-01');
    await userEvent.type(screen.getByLabelText('To date'), '2026-05-31');
    await userEvent.click(screen.getByRole('combobox', { name: 'Actor' }));
    await userEvent.click(await screen.findByRole('option', { name: /Gita Guard/ }));
    await userEvent.click(screen.getByRole('combobox', { name: 'Actions' }));
    const list = await screen.findByRole('listbox');
    await userEvent.click(within(list).getByRole('option', { name: 'EXITED' }));
    await userEvent.click(within(list).getByRole('option', { name: 'STARTED' }));
    await userEvent.keyboard('{Escape}');
    await userEvent.type(screen.getByLabelText('Interview reference'), 'IV-9');

    const expected = 'from=2026-05-01&to=2026-05-31&actorId=u-gita&action=EXITED%2CSTARTED&ref=IV-9';
    await waitFor(() => expect(calls.some((c) => c.path === '/api/admin/audit' && c.url === `/api/admin/audit?${expected}&page=0&size=50`)).toBe(true));
    await waitFor(() => expect(screen.getByRole('link', { name: 'Export CSV' })).toHaveAttribute('href', `/api/admin/audit/export?${expected}`));
  }, 20000);

  it('starts from the filters in the URL (bookmarked view) and does not leak page into the export', async () => {
    const calls = mockFetch(base());
    renderAdmin(<AuditLogPage />, '/admin/audit?ref=IV-1&action=EXITED&page=1');
    await screen.findByText('SETTING_CHANGED');
    expect(calls.some((c) => c.url === '/api/admin/audit?ref=IV-1&action=EXITED&page=1&size=50' || c.url === '/api/admin/audit?action=EXITED&ref=IV-1&page=1&size=50')).toBe(true);
    expect(screen.getByLabelText('Interview reference')).toHaveValue('IV-1');
    expect(screen.getByRole('link', { name: 'Export CSV' }).getAttribute('href')).toMatch(/^\/api\/admin\/audit\/export\?(?!.*page)/);
  });

  it('offers every AuditAction in the multi-select', async () => {
    mockFetch(base());
    renderAdmin(<AuditLogPage />);
    await screen.findByText('SETTING_CHANGED');
    await userEvent.click(screen.getByRole('combobox', { name: 'Actions' }));
    expect(within(await screen.findByRole('listbox')).getAllByRole('option')).toHaveLength(AUDIT_ACTIONS.length);
    expect(AUDIT_ACTIONS).toContain('EXPORT_CREATED');
  });

  it('server-side paging moves to the next page', async () => {
    const calls = mockFetch({ ...base(), 'GET /api/admin/audit': () => ({ items: [entry({})], total: 120, page: 0, size: 50 }) });
    renderAdmin(<AuditLogPage />);
    await screen.findByText('1-50 of 120');
    await userEvent.click(screen.getByRole('button', { name: 'Next' }));
    await waitFor(() => expect(calls.some((c) => c.url === '/api/admin/audit?page=1&size=50')).toBe(true));
  });

  it('a from date after the to date shows an error and does not query', async () => {
    const calls = mockFetch(base());
    renderAdmin(<AuditLogPage />, '/admin/audit?from=2026-06-01&to=2026-05-01');
    expect(await screen.findByText(/must not be after/)).toBeInTheDocument();
    expect(calls.some((c) => c.path === '/api/admin/audit')).toBe(false);
  });

  it('shows empty and error states', async () => {
    mockFetch({ ...base(), 'GET /api/admin/audit': () => ({ items: [], total: 0, page: 0, size: 50 }) });
    const { unmount } = renderAdmin(<AuditLogPage />);
    expect(await screen.findByText('No audit entries match these filters.')).toBeInTheDocument();
    unmount();
    mockFetch({ ...base(), 'GET /api/admin/audit': () => fail(500, 'INTERNAL_ERROR', 'Audit unavailable.') });
    renderAdmin(<AuditLogPage />);
    expect(await screen.findByRole('alert')).toHaveTextContent('Audit unavailable.');
  });
});
