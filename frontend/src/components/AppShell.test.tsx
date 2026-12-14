import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { AuthProvider } from '../auth/AuthContext';
import AppShell from './AppShell';

class FakeEventSource {
  static instances: FakeEventSource[] = [];
  readyState = 1;
  onopen: (() => void) | null = null;
  onerror: (() => void) | null = null;
  constructor(public url: string) { FakeEventSource.instances.push(this); }
  addEventListener() {}
  removeEventListener() {}
  close() { this.readyState = 2; }
}

function setup(role: string) {
  FakeEventSource.instances = [];
  (globalThis as unknown as { EventSource: unknown }).EventSource = FakeEventSource;
  const calls: string[] = [];
  globalThis.fetch = vi.fn(async (url: string, init?: RequestInit) => {
    calls.push(`${init?.method ?? 'GET'} ${url}`);
    if (url === '/api/auth/me') return new Response(JSON.stringify({ id: '1', name: 'Gita', email: 'g@x.io', role, mustChangePassword: false }));
    return new Response('{}');
  }) as unknown as typeof fetch;
  document.cookie = 'XSRF-TOKEN=abc';
  render(
    <QueryClientProvider client={new QueryClient()}>
      <MemoryRouter initialEntries={['/x']}>
        <AuthProvider>
          <Routes>
            <Route element={<AppShell />}><Route path="/x" element={<div>content</div>} /></Route>
            <Route path="/login" element={<div>login page</div>} />
          </Routes>
        </AuthProvider>
      </MemoryRouter>
    </QueryClientProvider>);
  return calls;
}

describe('AppShell', () => {
  it('shows only the guard navigation to a guard and opens exactly one live stream', async () => {
    setup('GUARD');
    expect(await screen.findByText('content')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'New check-in' })).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'Users' })).not.toBeInTheDocument();
    expect(FakeEventSource.instances).toHaveLength(1);
  });

  it('shows the admin menu to an admin', async () => {
    setup('ADMIN');
    for (const name of ['Dashboard', 'Users', 'Rooms', 'Settings', 'Email log', 'Audit log', 'Reports', 'Privacy', 'System health'])
      expect(await screen.findByRole('link', { name })).toBeInTheDocument();
  });

  it('the account button is a 48 px touch target', async () => {
    setup('GUARD');
    const button = await screen.findByRole('button', { name: /Account menu for Gita/ });
    expect(button).toHaveStyle({ width: '48px', height: '48px' });
  });

  it('logs out through the account menu and returns to the login page', async () => {
    const calls = setup('INTERVIEWER');
    await userEvent.click(await screen.findByRole('button', { name: /Account menu for Gita/ }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Log out' }));
    expect(await screen.findByText('login page')).toBeInTheDocument();
    expect(calls).toContain('POST /api/auth/logout');
  });
});
