import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import AckPage from './AckPage';

const preview = (state: string, others: object[] = []) => ({ state, candidateName: 'Asha Verma', room: 'Room 3B', ref: 'IV-1', overBySeconds: 240, others });

function mockFetch(handlers: Record<string, () => unknown>) {
  const calls: { method: string; url: string }[] = [];
  globalThis.fetch = vi.fn(async (url: string, init?: RequestInit) => {
    const method = init?.method ?? 'GET';
    calls.push({ method, url });
    const key = `${method} ${url}`;
    const body = handlers[key]?.() ?? {};
    return new Response(JSON.stringify(body), { status: handlers[key] ? 200 : 404 });
  }) as unknown as typeof fetch;
  return calls;
}

const renderPage = () => render(
  <MemoryRouter initialEntries={['/ack/tok123']}><Routes><Route path="/ack/:token" element={<AckPage />} /></Routes></MemoryRouter>);

beforeEach(() => { document.cookie = 'XSRF-TOKEN=abc'; });

describe('AckPage', () => {
  it('opening the link only shows the alert: it must NOT acknowledge (mail scanners)', async () => {
    const calls = mockFetch({ 'GET /api/public/acks/tok123': () => preview('OPEN') });
    renderPage();
    expect(await screen.findByRole('button', { name: 'Acknowledge' })).toBeInTheDocument();
    expect(screen.getByText(/Asha Verma/)).toBeInTheDocument();
    expect(calls.filter((c) => c.method !== 'GET')).toHaveLength(0);
  });

  it('one tap on Acknowledge sends a POST and shows success', async () => {
    const calls = mockFetch({ 'GET /api/public/acks/tok123': () => preview('OPEN'), 'POST /api/public/acks/tok123': () => ({ result: 'ACKNOWLEDGED' }) });
    renderPage();
    await userEvent.click(await screen.findByRole('button', { name: 'Acknowledge' }));
    expect(await screen.findByText(/The guard can now extend/)).toBeInTheDocument();
    expect(calls.filter((c) => c.method === 'POST')).toHaveLength(1);
  });

  it('offers "Acknowledge all" when there are other pending alerts', async () => {
    const calls = mockFetch({
      'GET /api/public/acks/tok123': () => preview('OPEN', [{ candidateName: 'Ravi', room: 'Room 1A', ref: 'IV-2', overBySeconds: 30 }]),
      'POST /api/public/acks/tok123': () => ({ result: 'ACKNOWLEDGED', alsoAcknowledged: 1 }),
    });
    renderPage();
    await userEvent.click(await screen.findByRole('button', { name: /Acknowledge all \(2\)/ }));
    await waitFor(() => expect(screen.getByText(/1 more alert/)).toBeInTheDocument());
    expect(calls.some((c) => c.method === 'POST')).toBe(true);
  });

  it.each([
    ['OUTDATED', /outdated/i], ['EXITED', /already left/i], ['TERMINATED', /must leave now/i],
    ['EXPIRED', /expired/i], ['ALREADY_ACKNOWLEDGED', /Acknowledged/],
  ])('state %s shows the right message and no button', async (state, text) => {
    mockFetch({ 'GET /api/public/acks/tok123': () => preview(state) });
    renderPage();
    expect(await screen.findByText(text)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Acknowledge' })).toBeNull();
  });

  it('an unknown link shows a generic message', async () => {
    mockFetch({});
    renderPage();
    expect(await screen.findByText('This link is not valid.')).toBeInTheDocument();
  });
});
