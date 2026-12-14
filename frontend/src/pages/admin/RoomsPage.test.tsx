import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import RoomsPage from './RoomsPage';
import { fail, mockFetch, renderAdmin } from './adminTestUtils';

const room = (o: object) => ({ id: 'r1', name: 'Room 3B', locationNote: '3rd floor', active: true, occupiedBy: 0, ...o });

describe('RoomsPage', () => {
  it('lists rooms with note, status and the in-use count', async () => {
    mockFetch({ 'GET /api/admin/rooms': () => [room({ occupiedBy: 2 }), room({ id: 'r2', name: 'Annex', locationNote: '', active: false })] });
    renderAdmin(<RoomsPage />);
    expect(await screen.findByText('Room 3B')).toBeInTheDocument();
    expect(screen.getByText('3rd floor')).toBeInTheDocument();
    expect(screen.getByText('2 in use')).toBeInTheDocument();
    expect(screen.getByText('Inactive')).toBeInTheDocument();
    expect(screen.getByText('Free')).toBeInTheDocument();
  });

  it('shows an empty state and a load error', async () => {
    mockFetch({ 'GET /api/admin/rooms': () => [] });
    const { unmount } = renderAdmin(<RoomsPage />);
    expect(await screen.findByText(/No rooms yet/)).toBeInTheDocument();
    unmount();
    mockFetch({ 'GET /api/admin/rooms': () => fail(500, 'INTERNAL_ERROR', 'Boom.') });
    renderAdmin(<RoomsPage />);
    expect(await screen.findByRole('alert')).toHaveTextContent('Boom.');
  });

  it('creates a room with a trimmed name and note', async () => {
    const calls = mockFetch({ 'GET /api/admin/rooms': () => [], 'POST /api/admin/rooms': () => ({ id: 'new' }) });
    renderAdmin(<RoomsPage />);
    await userEvent.click(await screen.findByRole('button', { name: 'New room' }));
    const dlg = await screen.findByRole('dialog', { name: 'New room' });
    await userEvent.click(within(dlg).getByRole('button', { name: 'Create room' }));
    expect(within(dlg).getByText('Room name is required.')).toBeInTheDocument();
    expect(calls.some((c) => c.method === 'POST')).toBe(false);
    await userEvent.type(within(dlg).getByLabelText(/Room name/), '  Lab 1 ');
    await userEvent.type(within(dlg).getByLabelText('Location note'), 'Basement');
    await userEvent.click(within(dlg).getByRole('button', { name: 'Create room' }));
    expect(await screen.findByText('Room "Lab 1" was created.')).toBeInTheDocument();
    expect(calls.find((c) => c.method === 'POST')?.body).toEqual({ name: 'Lab 1', locationNote: 'Basement' });
  });

  it('shows the ROOM_EXISTS message for a duplicate name and keeps the dialog open', async () => {
    mockFetch({ 'GET /api/admin/rooms': () => [room({})], 'POST /api/admin/rooms': () => fail(409, 'ROOM_EXISTS', 'A room with that name already exists.') });
    renderAdmin(<RoomsPage />);
    await userEvent.click(await screen.findByRole('button', { name: 'New room' }));
    const dlg = await screen.findByRole('dialog', { name: 'New room' });
    await userEvent.type(within(dlg).getByLabelText(/Room name/), 'Room 3B');
    await userEvent.click(within(dlg).getByRole('button', { name: 'Create room' }));
    expect(await within(dlg).findByRole('alert')).toHaveTextContent('A room with that name already exists.');
  });

  it('edits a room via PATCH', async () => {
    const calls = mockFetch({ 'GET /api/admin/rooms': () => [room({})], 'PATCH /api/admin/rooms/r1': () => ({ id: 'r1' }) });
    renderAdmin(<RoomsPage />);
    await userEvent.click(await screen.findByRole('button', { name: 'Edit Room 3B' }));
    const dlg = await screen.findByRole('dialog', { name: 'Edit room' });
    await userEvent.clear(within(dlg).getByLabelText('Location note'));
    await userEvent.type(within(dlg).getByLabelText('Location note'), '4th floor');
    await userEvent.click(within(dlg).getByRole('button', { name: 'Save changes' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'PATCH')?.body).toEqual({ name: 'Room 3B', locationNote: '4th floor' }));
  });

  it('deactivate asks for confirmation; activate works too', async () => {
    const calls = mockFetch({
      'GET /api/admin/rooms': () => [room({}), room({ id: 'r2', name: 'Annex', active: false })],
      'POST /api/admin/rooms/r1/deactivate': () => ({ id: 'r1', active: false }),
      'POST /api/admin/rooms/r2/activate': () => ({ id: 'r2', active: true }),
    });
    renderAdmin(<RoomsPage />);
    await userEvent.click(await screen.findByRole('button', { name: 'Deactivate Room 3B' }));
    expect(calls.some((c) => c.method === 'POST')).toBe(false);
    await userEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Deactivate' }));
    expect(await screen.findByText('Room "Room 3B" was deactivated.')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Activate Annex' }));
    await userEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Activate' }));
    await waitFor(() => expect(calls.map((c) => c.path)).toContain('/api/admin/rooms/r2/activate'));
  });
});
