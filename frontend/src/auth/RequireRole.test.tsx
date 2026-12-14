import { render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import RequireRole from './RequireRole';
import { AuthProvider } from './AuthContext';

function mockMe(me: object | null) {
  globalThis.fetch = vi.fn(async () => me
    ? new Response(JSON.stringify(me), { status: 200 })
    : new Response(JSON.stringify({ code: 'UNAUTHENTICATED', message: 'Please log in.' }), { status: 401 })) as unknown as typeof fetch;
}

function renderAt(path: string) {
  return render(
    <QueryClientProvider client={new QueryClient()}>
      <MemoryRouter initialEntries={[path]}>
        <AuthProvider>
          <Routes>
            <Route path="/login" element={<div>login page</div>} />
            <Route path="/change-password" element={<div>change password page</div>} />
            <Route path="/guard" element={<div>guard home</div>} />
            <Route element={<RequireRole roles={['ADMIN']} />}><Route path="/admin/users" element={<div>admin users</div>} /></Route>
          </Routes>
        </AuthProvider>
      </MemoryRouter>
    </QueryClientProvider>);
}

const me = (role: string, mustChangePassword = false) => ({ id: '1', name: 'N', email: 'n@x.io', role, mustChangePassword });

describe('RequireRole', () => {
  it('sends anonymous visitors to the login page', async () => {
    mockMe(null);
    renderAt('/admin/users');
    expect(await screen.findByText('login page')).toBeInTheDocument();
  });
  it('sends a user who must change the password to the change-password page', async () => {
    mockMe(me('ADMIN', true));
    renderAt('/admin/users');
    expect(await screen.findByText('change password page')).toBeInTheDocument();
  });
  it('sends a user with the wrong role to their own home', async () => {
    mockMe(me('GUARD'));
    renderAt('/admin/users');
    expect(await screen.findByText('guard home')).toBeInTheDocument();
  });
  it('lets the right role in', async () => {
    mockMe(me('ADMIN'));
    renderAt('/admin/users');
    expect(await screen.findByText('admin users')).toBeInTheDocument();
  });
});
