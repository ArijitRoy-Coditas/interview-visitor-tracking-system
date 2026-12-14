import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { AuthProvider } from '../auth/AuthContext';
import ChangePasswordPage from './ChangePasswordPage';
import ForgotPasswordPage from './ForgotPasswordPage';
import LoginPage from './LoginPage';
import SetPasswordPage from './SetPasswordPage';

interface Call { method: string; url: string; body?: unknown }
type Reply = { status?: number; body: unknown };

function mockFetch(handlers: Record<string, Reply | (() => Reply)>): Call[] {
  const calls: Call[] = [];
  globalThis.fetch = vi.fn(async (url: string, init?: RequestInit) => {
    const method = init?.method ?? 'GET';
    calls.push({ method, url, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    const h = handlers[`${method} ${url}`];
    const r = typeof h === 'function' ? h() : h;
    if (!r) return new Response(JSON.stringify({ code: 'NOT_FOUND', message: 'x' }), { status: 404 });
    return new Response(JSON.stringify(r.body), { status: r.status ?? 200 });
  }) as unknown as typeof fetch;
  return calls;
}

const unauth: Reply = { status: 401, body: { code: 'UNAUTHENTICATED', message: 'Please log in.' } };
const me = (role = 'GUARD', mustChangePassword = false): Reply => ({ body: { id: '1', name: 'Gita', email: 'gita@x.io', role, mustChangePassword } });

function renderApp(path: string) {
  return render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <MemoryRouter initialEntries={[path]}>
        <AuthProvider>
          <Routes>
            <Route path="/login" element={<LoginPage />} />
            <Route path="/forgot-password" element={<ForgotPasswordPage />} />
            <Route path="/set-password/:token" element={<SetPasswordPage />} />
            <Route path="/change-password" element={<ChangePasswordPage />} />
            <Route path="/guard" element={<div>guard home</div>} />
            <Route path="/admin" element={<div>admin home</div>} />
            <Route path="/ack/x" element={<div>ack page</div>} />
          </Routes>
        </AuthProvider>
      </MemoryRouter>
    </QueryClientProvider>);
}

beforeEach(() => { document.cookie = 'XSRF-TOKEN=abc'; });

describe('LoginPage', () => {
  it('logs in and goes to the role home', async () => {
    const calls = mockFetch({ 'GET /api/auth/me': unauth, 'POST /api/auth/login': me('GUARD') });
    renderApp('/login');
    await userEvent.type(await screen.findByLabelText(/email/i), ' gita@x.io ');
    await userEvent.type(screen.getByLabelText(/password/i), 'Secret-pass-123');
    await userEvent.click(screen.getByRole('button', { name: 'Log in' }));
    expect(await screen.findByText('guard home')).toBeInTheDocument();
    expect(calls.find((c) => c.method === 'POST')?.body).toEqual({ email: 'gita@x.io', password: 'Secret-pass-123' });
  });

  it('follows a safe ?next= and ignores an external one', async () => {
    mockFetch({ 'GET /api/auth/me': unauth, 'POST /api/auth/login': me('GUARD') });
    const { unmount } = renderApp('/login?next=%2Fack%2Fx');
    await userEvent.type(await screen.findByLabelText(/email/i), 'g@x.io');
    await userEvent.type(screen.getByLabelText(/password/i), 'Secret-pass-123');
    await userEvent.click(screen.getByRole('button', { name: 'Log in' }));
    expect(await screen.findByText('ack page')).toBeInTheDocument();
    unmount();

    mockFetch({ 'GET /api/auth/me': unauth, 'POST /api/auth/login': me('GUARD') });
    renderApp('/login?next=%2F%2Fevil.example');
    await userEvent.type(await screen.findByLabelText(/email/i), 'g@x.io');
    await userEvent.type(screen.getByLabelText(/password/i), 'Secret-pass-123');
    await userEvent.click(screen.getByRole('button', { name: 'Log in' }));
    expect(await screen.findByText('guard home')).toBeInTheDocument();
  });

  it('sends a user who must change the password to the change-password page', async () => {
    mockFetch({ 'GET /api/auth/me': unauth, 'POST /api/auth/login': me('ADMIN', true) });
    renderApp('/login');
    await userEvent.type(await screen.findByLabelText(/email/i), 'a@x.io');
    await userEvent.type(screen.getByLabelText(/password/i), 'ChangeMe-Admin-123');
    await userEvent.click(screen.getByRole('button', { name: 'Log in' }));
    expect(await screen.findByText(/must choose a new password/i)).toBeInTheDocument();
  });

  it('shows one generic message for a wrong password and clears the field', async () => {
    mockFetch({ 'GET /api/auth/me': unauth, 'POST /api/auth/login': { status: 401, body: { code: 'LOGIN_FAILED', message: 'Email or password is wrong.' } } });
    renderApp('/login');
    await userEvent.type(await screen.findByLabelText(/email/i), 'a@x.io');
    await userEvent.type(screen.getByLabelText(/password/i), 'nope');
    await userEvent.click(screen.getByRole('button', { name: 'Log in' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Email or password is wrong.');
    expect(screen.getByLabelText(/password/i)).toHaveValue('');
  });

  it('shows the lockout message from the server (HTTP 423)', async () => {
    mockFetch({ 'GET /api/auth/me': unauth, 'POST /api/auth/login': { status: 423, body: { code: 'ACCOUNT_LOCKED', message: 'Too many wrong attempts. The account is locked for a while.' } } });
    renderApp('/login');
    await userEvent.type(await screen.findByLabelText(/email/i), 'a@x.io');
    await userEvent.type(screen.getByLabelText(/password/i), 'whatever-123');
    await userEvent.click(screen.getByRole('button', { name: 'Log in' }));
    expect(await screen.findByRole('alert')).toHaveTextContent(/locked/i);
  });

  it('skips the form when already logged in', async () => {
    mockFetch({ 'GET /api/auth/me': me('ADMIN') });
    renderApp('/login');
    expect(await screen.findByText('admin home')).toBeInTheDocument();
  });
});

describe('ForgotPasswordPage', () => {
  it('always shows the same neutral confirmation', async () => {
    const calls = mockFetch({ 'GET /api/auth/me': unauth, 'POST /api/auth/forgot-password': { body: { message: 'If that email exists, we sent a link.' } } });
    renderApp('/forgot-password');
    await userEvent.type(await screen.findByLabelText(/email/i), 'who@x.io');
    await userEvent.click(screen.getByRole('button', { name: 'Send link' }));
    expect(await screen.findByText(/If that email exists, we sent a link/)).toBeInTheDocument();
    expect(calls.find((c) => c.method === 'POST')?.body).toEqual({ email: 'who@x.io' });
  });
});

describe('SetPasswordPage (invite and reset links)', () => {
  async function fill(pw: string, again: string) {
    await userEvent.type(await screen.findByLabelText(/^New password/), pw);
    await userEvent.type(screen.getByLabelText(/^Repeat the new password/), again);
    await userEvent.click(screen.getByRole('button', { name: 'Save password' }));
  }

  it('sends the token from the link with the new password and offers to log in', async () => {
    const calls = mockFetch({ 'GET /api/auth/me': unauth, 'POST /api/auth/reset-password': { body: { message: 'Password updated.' } } });
    renderApp('/set-password/tok_123');
    await fill('Correct-horse-9', 'Correct-horse-9');
    expect(await screen.findByText(/Your password has been set/)).toBeInTheDocument();
    expect(calls.find((c) => c.method === 'POST')?.body).toEqual({ token: 'tok_123', newPassword: 'Correct-horse-9' });
    expect(screen.getByRole('link', { name: 'Go to log in' })).toHaveAttribute('href', '/login');
  });

  it('blocks a short password and a mismatch without calling the server', async () => {
    const calls = mockFetch({ 'GET /api/auth/me': unauth });
    renderApp('/set-password/tok_123');
    await fill('short', 'short');
    expect(await screen.findByRole('alert')).toHaveTextContent('at least 10 characters');
    await userEvent.clear(screen.getByLabelText(/^New password/));
    await userEvent.clear(screen.getByLabelText(/^Repeat the new password/));
    await fill('Correct-horse-9', 'Correct-horse-8');
    expect(await screen.findByRole('alert')).toHaveTextContent('do not match');
    expect(calls.filter((c) => c.method === 'POST')).toHaveLength(0);
  });

  it('explains a used or expired link and links to a new request', async () => {
    mockFetch({ 'GET /api/auth/me': unauth, 'POST /api/auth/reset-password': { status: 400, body: { code: 'TOKEN_INVALID', message: 'This link is not valid any more.' } } });
    renderApp('/set-password/old');
    await fill('Correct-horse-9', 'Correct-horse-9');
    expect(await screen.findByText(/not valid any more/)).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Request a new link' })).toHaveAttribute('href', '/forgot-password');
  });

  it('shows the server password-policy message', async () => {
    mockFetch({ 'GET /api/auth/me': unauth, 'POST /api/auth/reset-password': { status: 400, body: { code: 'WEAK_PASSWORD', message: 'That password is too common. Please choose another.' } } });
    renderApp('/set-password/tok');
    await fill('password1234', 'password1234');
    expect(await screen.findByRole('alert')).toHaveTextContent('too common');
  });
});

describe('ChangePasswordPage', () => {
  it('sends current and new password, updates the user and leaves the forced screen', async () => {
    const calls = mockFetch({
      'GET /api/auth/me': me('GUARD', true),
      'POST /api/auth/change-password': me('GUARD', false),
    });
    renderApp('/change-password');
    await userEvent.type(await screen.findByLabelText(/^Current password/), 'ChangeMe-123');
    await userEvent.type(screen.getByLabelText(/^New password/), 'Correct-horse-9');
    await userEvent.type(screen.getByLabelText(/^Repeat the new password/), 'Correct-horse-9');
    await userEvent.click(screen.getByRole('button', { name: 'Change password' }));
    expect(await screen.findByText('guard home')).toBeInTheDocument();
    expect(calls.find((c) => c.method === 'POST')?.body).toEqual({ currentPassword: 'ChangeMe-123', newPassword: 'Correct-horse-9' });
  });

  it('shows the wrong-current-password error and stays', async () => {
    mockFetch({ 'GET /api/auth/me': me('GUARD', false), 'POST /api/auth/change-password': { status: 400, body: { code: 'WRONG_PASSWORD', message: 'The current password is not correct.' } } });
    renderApp('/change-password');
    await userEvent.type(await screen.findByLabelText(/^Current password/), 'bad');
    await userEvent.type(screen.getByLabelText(/^New password/), 'Correct-horse-9');
    await userEvent.type(screen.getByLabelText(/^Repeat the new password/), 'Correct-horse-9');
    await userEvent.click(screen.getByRole('button', { name: 'Change password' }));
    await waitFor(() => expect(screen.getByRole('alert')).toHaveTextContent('current password is not correct'));
  });

  it('is not usable when logged out', async () => {
    mockFetch({ 'GET /api/auth/me': unauth });
    renderApp('/change-password');
    expect(await screen.findByLabelText(/email/i)).toBeInTheDocument(); // bounced to /login
  });
});
