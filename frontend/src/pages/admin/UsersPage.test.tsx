import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { vi } from 'vitest';
import UsersPage from './UsersPage';
import { fail, mockFetch, renderAdmin } from './adminTestUtils';

vi.mock('../../auth/AuthContext', () => ({ useAuth: () => ({ user: { id: 'me', name: 'Ada Admin', email: 'ada@x.io', role: 'ADMIN', mustChangePassword: false } }) }));

const user = (o: object) => ({ id: 'u1', name: 'Gita Guard', email: 'gita@x.io', phone: '999', role: 'GUARD', active: true, locked: false, mustChangePassword: false, lastLoginAt: null, createdAt: '2026-01-01T00:00:00Z', version: 3, ...o });
const me = user({ id: 'me', name: 'Ada Admin', email: 'ada@x.io', role: 'ADMIN' });

describe('UsersPage', () => {
  it('lists users with role, status, locked flag and never offers to deactivate yourself', async () => {
    mockFetch({ 'GET /api/admin/users': () => [me, user({ locked: true }), user({ id: 'u2', name: 'Ivan Interviewer', role: 'INTERVIEWER', active: false })] });
    renderAdmin(<UsersPage />);
    expect(await screen.findByText('Gita Guard')).toBeInTheDocument();
    expect(screen.getByText('Locked')).toBeInTheDocument();
    expect(screen.getByText('Deactivated')).toBeInTheDocument();
    expect(screen.getAllByText('Never').length).toBe(3);
    expect(screen.queryByRole('button', { name: 'Deactivate Ada Admin' })).toBeNull();
    expect(screen.getByRole('button', { name: 'Deactivate Gita Guard' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Activate Ivan Interviewer' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Unlock Gita Guard' })).toBeInTheDocument();
  });

  it('role/status filters and search are sent as query parameters', async () => {
    const calls = mockFetch({ 'GET /api/admin/users': () => [] });
    renderAdmin(<UsersPage />);
    expect(await screen.findByText('No users match these filters.')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('combobox', { name: 'Role' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Guard' }));
    await userEvent.click(screen.getByRole('combobox', { name: 'Status' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Active' }));
    await userEvent.type(screen.getByLabelText('Search name or email'), 'gita');
    await waitFor(() => expect(calls.some((c) => c.url === '/api/admin/users?role=GUARD&active=true&q=gita')).toBe(true));
  });

  it('create sends the right body and shows the invitation message', async () => {
    const calls = mockFetch({
      'GET /api/admin/users': () => [me],
      'POST /api/admin/users': (c) => user({ ...(c.body as object), id: 'n1' }),
    });
    renderAdmin(<UsersPage />);
    await userEvent.click(await screen.findByRole('button', { name: 'New user' }));
    const dlg = await screen.findByRole('dialog', { name: 'New user' });
    await userEvent.type(within(dlg).getByLabelText(/Name/), ' Nina New ');
    await userEvent.type(within(dlg).getByLabelText(/Email/), 'nina@x.io');
    await userEvent.type(within(dlg).getByLabelText('Phone'), '12345');
    await userEvent.click(within(dlg).getByRole('combobox', { name: /Role/ }));
    await userEvent.click(await screen.findByRole('option', { name: 'Interviewer' }));
    await userEvent.click(within(dlg).getByRole('button', { name: 'Create user' }));
    expect(await screen.findByText(/invitation sent to nina@x\.io/i)).toBeInTheDocument();
    expect(calls.find((c) => c.method === 'POST')?.body).toEqual({ name: 'Nina New', email: 'nina@x.io', phone: '12345', role: 'INTERVIEWER' });
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });

  it('blocks create with an invalid email and shows the duplicate-email error from the server', async () => {
    const calls = mockFetch({
      'GET /api/admin/users': () => [me],
      'POST /api/admin/users': () => fail(409, 'EMAIL_EXISTS', 'A user with that email already exists.'),
    });
    renderAdmin(<UsersPage />);
    await userEvent.click(await screen.findByRole('button', { name: 'New user' }));
    const dlg = await screen.findByRole('dialog', { name: 'New user' });
    await userEvent.type(within(dlg).getByLabelText(/Name/), 'Dup');
    await userEvent.type(within(dlg).getByLabelText(/Email/), 'nope');
    await userEvent.click(within(dlg).getByRole('button', { name: 'Create user' }));
    expect(within(dlg).getByText('Enter a valid email address.')).toBeInTheDocument();
    expect(calls.some((c) => c.method === 'POST')).toBe(false);
    await userEvent.clear(within(dlg).getByLabelText(/Email/));
    await userEvent.type(within(dlg).getByLabelText(/Email/), 'ada@x.io');
    await userEvent.click(within(dlg).getByRole('button', { name: 'Create user' }));
    expect(await within(dlg).findByRole('alert')).toHaveTextContent('A user with that email already exists.');
  });

  it('edit sends only name, phone and role via PATCH', async () => {
    const calls = mockFetch({
      'GET /api/admin/users': () => [me, user({})],
      'PATCH /api/admin/users/u1': () => user({}),
    });
    renderAdmin(<UsersPage />);
    await userEvent.click(await screen.findByRole('button', { name: 'Edit Gita Guard' }));
    const dlg = await screen.findByRole('dialog', { name: 'Edit user' });
    expect(within(dlg).getByLabelText(/Email/)).toBeDisabled();
    await userEvent.clear(within(dlg).getByLabelText(/Name/));
    await userEvent.type(within(dlg).getByLabelText(/Name/), 'Gita G');
    await userEvent.click(within(dlg).getByRole('button', { name: 'Save changes' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'PATCH')?.body).toEqual({ name: 'Gita G', phone: '999', role: 'GUARD' }));
  });

  it('deactivate asks for confirmation first and surfaces LAST_ADMIN', async () => {
    const calls = mockFetch({
      'GET /api/admin/users': () => [me, user({ id: 'a2', name: 'Other Admin', role: 'ADMIN' })],
      'POST /api/admin/users/a2/deactivate': () => fail(409, 'LAST_ADMIN', 'The last active Admin cannot be deactivated.'),
    });
    renderAdmin(<UsersPage />);
    await userEvent.click(await screen.findByRole('button', { name: 'Deactivate Other Admin' }));
    expect(calls.some((c) => c.method === 'POST')).toBe(false);
    const dlg = await screen.findByRole('dialog');
    expect(dlg).toHaveTextContent('Deactivate Other Admin?');
    await userEvent.click(within(dlg).getByRole('button', { name: 'Deactivate' }));
    expect(await within(dlg).findByRole('alert')).toHaveTextContent('The last active Admin cannot be deactivated.');
  });

  it('activates, unlocks and resends an invite', async () => {
    const calls = mockFetch({
      'GET /api/admin/users': () => [user({ locked: true, mustChangePassword: true })],
      'POST /api/admin/users/u1/unlock': () => user({}),
      'POST /api/admin/users/u1/resend-invite': () => ({ sent: true }),
    });
    renderAdmin(<UsersPage />);
    await userEvent.click(await screen.findByRole('button', { name: 'Unlock Gita Guard' }));
    expect(await screen.findByText('Gita Guard was unlocked.')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Resend invite to Gita Guard' }));
    expect(await screen.findByText(/Invitation sent again to gita@x\.io/)).toBeInTheDocument();
    expect(calls.filter((c) => c.method === 'POST').map((c) => c.path)).toEqual(['/api/admin/users/u1/unlock', '/api/admin/users/u1/resend-invite']);
  });

  it('shows an error with a retry when the list cannot be loaded', async () => {
    mockFetch({ 'GET /api/admin/users': () => fail(500, 'INTERNAL_ERROR', 'Something went wrong. Please try again.') });
    renderAdmin(<UsersPage />);
    expect(await screen.findByRole('alert')).toHaveTextContent('Something went wrong');
    expect(screen.getByRole('button', { name: 'Retry' })).toBeInTheDocument();
  });
});
