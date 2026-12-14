import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router-dom';
import CheckInPage from './CheckInPage';

const INTERVIEWER = '11111111-1111-4111-8111-111111111111';
const ROOM = '22222222-2222-4222-8222-222222222222';

const card = {
  id: 'iv-1', ref: 'IV-2026-0001', candidateName: 'Asha Verma', position: 'Java Developer', interviewerName: 'P. Mehta', roomName: 'Room 3B',
  allottedMinutes: 45, deadlineAt: '2026-01-01T10:45:00Z', photoUrl: '/api/interviews/iv-1/photo', status: 'CHECKED_IN',
};

interface PostCall { headers: Record<string, string>; form: FormData }
let posts: PostCall[] = [];
type PostHandler = (n: number) => Response | Promise<Response>;

const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status });
const apiError = (status: number, code: string, message: string, fields?: object) => json({ status, code, message, fields }, status);

function mockServer(post: PostHandler, rooms: object[] = [{ id: ROOM, name: 'Room 3B', locationNote: '', active: true, occupiedBy: 0 }], publicSettings: object = {}) {
  posts = [];
  globalThis.fetch = vi.fn(async (url: string, init?: RequestInit) => {
    const method = init?.method ?? 'GET';
    if (method === 'POST' && url === '/api/guard/check-ins') {
      posts.push({ headers: (init?.headers ?? {}) as Record<string, string>, form: init?.body as FormData });
      return post(posts.length);
    }
    if (url === '/api/settings/public') return json({ defaultInterviewMinutes: 45, retentionDays: 90, roomDoubleBooking: 'WARN', extensionMinutes: 15, companyTimezone: 'UTC', ...publicSettings });
    if (url === '/api/lookups/interviewers') return json([{ id: INTERVIEWER, name: 'P. Mehta' }]);
    if (url === '/api/lookups/rooms') return json(rooms);
    return json({}, 404);
  }) as unknown as typeof fetch;
}

function readBlob(b: Blob): Promise<string> {
  return new Promise((res, rej) => { const r = new FileReader(); r.onload = () => res(String(r.result)); r.onerror = rej; r.readAsText(b); });
}
const dataPart = async (p: PostCall) => JSON.parse(await readBlob(p.form.get('data') as Blob));

const stream = { getTracks: () => [{ stop: vi.fn() }] } as unknown as MediaStream;

beforeEach(() => {
  document.cookie = 'XSRF-TOKEN=abc';
  HTMLCanvasElement.prototype.getContext = vi.fn(() => ({ drawImage: vi.fn() })) as never;
  HTMLCanvasElement.prototype.toBlob = function (cb: BlobCallback, type?: string) { cb(new Blob(['jpeg-bytes'], { type })); };
  URL.createObjectURL = vi.fn(() => 'blob:preview');
  URL.revokeObjectURL = vi.fn();
  Object.defineProperty(HTMLVideoElement.prototype, 'videoWidth', { configurable: true, get: () => 1280 });
  Object.defineProperty(HTMLVideoElement.prototype, 'videoHeight', { configurable: true, get: () => 720 });
  Object.defineProperty(navigator, 'mediaDevices', { configurable: true, value: { getUserMedia: vi.fn().mockResolvedValue(stream) } });
});

function renderPage() {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(<QueryClientProvider client={qc}><MemoryRouter><CheckInPage /></MemoryRouter></QueryClientProvider>);
}

const saveButton = () => screen.getByRole('button', { name: /^(Save check-in|Retry save|Saving…)$/ });

async function takePhoto() {
  await userEvent.click(await screen.findByRole('button', { name: 'Take photo' }));
  await screen.findByAltText('Captured candidate photo');
}

/** typing char by char is slow in jsdom: click + paste gives the same input events */
async function enter(el: HTMLElement, text: string) { await userEvent.click(el); await userEvent.paste(text); }

async function fillText() {
  await enter(screen.getByLabelText(/full name/i), 'Asha Verma');
  await enter(screen.getByLabelText(/^phone/i), '+91 98000 00000');
  await enter(screen.getByLabelText(/^email/i), 'asha@example.com');
  await enter(screen.getByLabelText(/^position/i), 'Java Developer');
  await waitFor(() => expect(within(screen.getByLabelText(/^interviewer/i)).getAllByRole('option').length).toBeGreaterThan(1));
  await userEvent.selectOptions(screen.getByLabelText(/^interviewer/i), INTERVIEWER);
  await waitFor(() => expect(within(screen.getByLabelText(/^room/i)).getAllByRole('option').length).toBeGreaterThan(1));
  await userEvent.selectOptions(screen.getByLabelText(/^room/i), ROOM);
}

async function fillAll() {
  await takePhoto();
  await fillText();
  await userEvent.click(screen.getByLabelText('Candidate has been informed'));
}

describe('CheckInPage validation', () => {
  it('keeps Save disabled until all required fields, the photo and the notice are done', async () => {
    mockServer(() => json(card, 201));
    renderPage();
    await screen.findByRole('button', { name: 'Take photo' });
    expect(saveButton()).toBeDisabled();
    expect(screen.getByText(/Still needed:.*photo/)).toBeInTheDocument();

    await fillText();
    expect(saveButton()).toBeDisabled(); // no photo, no notice yet
    await takePhoto();
    expect(saveButton()).toBeDisabled(); // notice missing
    expect(screen.getByText(/Still needed:.*informed/)).toBeInTheDocument();
    await userEvent.click(screen.getByLabelText('Candidate has been informed'));
    expect(saveButton()).toBeEnabled();
  });

  it('shows the consent line with the retention days and defaults the minutes from settings', async () => {
    mockServer(() => json(card, 201));
    renderPage();
    expect(await screen.findByText(/kept for 90 days for security and attendance purposes/)).toBeInTheDocument();
    await waitFor(() => expect(screen.getByLabelText(/allotted minutes/i)).toHaveValue(45));
  });

  it('validates inline like the server does (phone, email, minutes) and blocks Save', async () => {
    mockServer(() => json(card, 201));
    renderPage();
    await fillAll();
    expect(saveButton()).toBeEnabled();

    const phone = screen.getByLabelText(/^phone/i);
    await userEvent.clear(phone);
    await userEvent.paste('12345');
    await userEvent.tab();
    expect(await screen.findByText(/7 to 15 digits \(an optional \+/)).toBeInTheDocument();
    expect(saveButton()).toBeDisabled();
    await userEvent.clear(phone);
    await userEvent.paste('(98000) 000-00');
    expect(saveButton()).toBeEnabled();

    const minutes = screen.getByLabelText(/allotted minutes/i);
    await userEvent.clear(minutes);
    await userEvent.paste('4');
    await userEvent.tab();
    expect(await screen.findByText(/between 5 and 480/)).toBeInTheDocument();
    expect(saveButton()).toBeDisabled();
  });

  it('flags a room that is in use and marks it in the list', async () => {
    mockServer(() => json(card, 201), [{ id: ROOM, name: 'Room 3B', locationNote: '', active: true, occupiedBy: 1 }]);
    renderPage();
    await waitFor(() => expect(screen.getByRole('option', { name: 'Room 3B (in use)' })).toBeInTheDocument());
    await userEvent.selectOptions(screen.getByLabelText(/^room/i), ROOM);
    expect(screen.getByText(/in use right now/)).toBeInTheDocument();
  });
});

describe('CheckInPage submit', () => {
  it('sends multipart: JSON `data` part (application/json) + JPEG `photo` part, then shows the confirmation card', async () => {
    mockServer(() => json(card, 201));
    renderPage();
    await fillAll();
    await enter(screen.getByLabelText(/ID number/i), '1234 5678 9012');
    await userEvent.selectOptions(screen.getByLabelText(/ID proof type/i), 'AADHAAR');
    await userEvent.click(saveButton());

    expect(await screen.findByText(/Checked in\. The interview clock is running/)).toBeInTheDocument();
    expect(posts).toHaveLength(1);
    expect(posts[0].headers['X-XSRF-TOKEN']).toBe('abc');
    expect(Object.keys(posts[0].headers).map((h) => h.toLowerCase())).not.toContain('content-type'); // the browser adds the multipart boundary
    const dataFile = posts[0].form.get('data') as File;
    expect(dataFile.type).toBe('application/json');
    const body = await dataPart(posts[0]);
    expect(body).toMatchObject({
      fullName: 'Asha Verma', phone: '+91 98000 00000', email: 'asha@example.com', position: 'Java Developer', idProofType: 'AADHAAR',
      idProofNumber: '1234 5678 9012', interviewerId: INTERVIEWER, roomId: ROOM, allottedMinutes: 45, confirmRoomConflict: false, noticeAcknowledged: true,
    });
    expect(body.clientRequestId).toMatch(/^[0-9a-f-]{36}$/);
    const photo = posts[0].form.get('photo') as File;
    expect(photo.name).toBe('photo.jpg');
    expect(photo.type).toBe('image/jpeg');

    // confirmation card
    expect(screen.getByText('Room 3B')).toBeInTheDocument();
    expect(screen.getByText('P. Mehta')).toBeInTheDocument();
    expect(screen.getByText(/10:45 \(45 min\)/)).toBeInTheDocument();
    expect(screen.getByText('IV-2026-0001')).toBeInTheDocument();
    expect(screen.getByAltText('Photo of Asha Verma')).toHaveAttribute('src', '/api/interviews/iv-1/photo');
    expect(screen.getByRole('link', { name: 'Back to dashboard' })).toHaveAttribute('href', '/guard');
  });

  it('keeps the same clientRequestId when retrying after a network error, and a fresh one for the next candidate', async () => {
    mockServer((n) => { if (n === 1) throw new TypeError('Failed to fetch'); return json(card, 201); });
    renderPage();
    await fillAll();
    await userEvent.click(saveButton());

    expect(await screen.findByText(/Could not reach the server/)).toBeInTheDocument();
    // data is still there, the button became a retry
    expect(screen.getByLabelText(/full name/i)).toHaveValue('Asha Verma');
    await userEvent.click(screen.getByRole('button', { name: 'Retry save' }));
    await screen.findByText(/Checked in\./);

    expect(posts).toHaveLength(2);
    const [a, b] = [await dataPart(posts[0]), await dataPart(posts[1])];
    expect(b.clientRequestId).toBe(a.clientRequestId);

    // "Check in another" resets everything incl. the request id
    await userEvent.click(screen.getByRole('button', { name: 'Check in another' }));
    expect(screen.getByLabelText(/full name/i)).toHaveValue('');
    await fillAll();
    await userEvent.click(saveButton());
    await screen.findByText(/Checked in\./);
    expect((await dataPart(posts[2])).clientRequestId).not.toBe(a.clientRequestId);
  });

  it('ROOM_OCCUPIED asks for confirmation, then re-sends with confirmRoomConflict:true (same request id)', async () => {
    mockServer((n) => (n === 1 ? apiError(409, 'ROOM_OCCUPIED', 'This room is already in use (IV-1). Confirm to continue anyway.') : json(card, 201)));
    renderPage();
    await fillAll();
    await userEvent.click(saveButton());

    const dialog = await screen.findByRole('dialog', { name: 'This room is in use — check in anyway?' });
    expect(within(dialog).getByText(/already in use \(IV-1\)/)).toBeInTheDocument();
    expect(posts).toHaveLength(1);
    expect((await dataPart(posts[0])).confirmRoomConflict).toBe(false);

    await userEvent.click(within(dialog).getByRole('button', { name: 'Check in anyway' }));
    await screen.findByText(/Checked in\./);
    expect(posts).toHaveLength(2);
    const second = await dataPart(posts[1]);
    expect(second.confirmRoomConflict).toBe(true);
    expect(second.clientRequestId).toBe((await dataPart(posts[0])).clientRequestId);
  });

  it('cancelling the room confirmation sends nothing more', async () => {
    mockServer(() => apiError(409, 'ROOM_OCCUPIED', 'This room is already in use (IV-1). Confirm to continue anyway.'));
    renderPage();
    await fillAll();
    await userEvent.click(saveButton());
    const dialog = await screen.findByRole('dialog');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(posts).toHaveLength(1);
  });

  it('DUPLICATE_CANDIDATE shows the server message naming the existing visit', async () => {
    mockServer(() => apiError(409, 'DUPLICATE_CANDIDATE', 'This candidate is already checked in (IV-2026-0007). Mark that visit as exited first.'));
    renderPage();
    await fillAll();
    await userEvent.click(saveButton());
    expect(await screen.findByRole('alert', {}, { timeout: 2000 }).then((a) => a.textContent)).toContain('IV-2026-0007');
    expect(screen.queryByRole('dialog')).toBeNull();
  });

  it('ROOM_BLOCKED is just an error on the room field', async () => {
    mockServer(() => apiError(409, 'ROOM_BLOCKED', 'This room is in use (IV-9). Pick another room.'));
    renderPage();
    await fillAll();
    await userEvent.click(saveButton());
    await waitFor(() => expect(screen.getAllByText(/Pick another room/).length).toBeGreaterThan(0));
    expect(screen.queryByRole('dialog')).toBeNull();
  });

  it('maps server field errors (PHONE_INVALID) and photo errors to their place', async () => {
    mockServer((n) => (n === 1 ? apiError(400, 'PHONE_INVALID', 'Phone must have 7 to 15 digits.') : apiError(415, 'PHOTO_TYPE', 'The photo must be a JPEG or PNG image.')));
    renderPage();
    await fillAll();
    await userEvent.click(saveButton());
    await waitFor(() => expect(screen.getByLabelText(/^phone/i)).toHaveAttribute('aria-invalid', 'true'));
    await userEvent.click(saveButton());
    await waitFor(() => expect(screen.getAllByText('The photo must be a JPEG or PNG image.').length).toBeGreaterThan(0));
  });
});
