import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import PrivacyPage from './PrivacyPage';
import { fail, mockFetch, renderAdmin } from '../adminTestUtils';

const status = (o: object = {}) => ({
  retentionDays: 90, auditRetentionDays: 365, timeZone: 'Asia/Kolkata', cutoff: '2026-09-15T10:00:00Z', nextRunAt: '2026-12-15T20:30:00Z', nextRunPending: false,
  candidatesDue: 4, overdueMoreThan2Days: 0, purgedTotal: 12, auditRowsDue: 7, orphanPhotos: 1, insideNow: 3, ...o,
});
const found = (o: object = {}) => ({
  candidateId: 'c1', interviewId: 'i1', ref: 'IV-20261201-0001', name: 'Asha Verma', position: 'Developer', status: 'EXITED', exitedAt: '2026-12-01T10:00:00Z',
  purged: false, canErase: true, idProofType: 'PASSPORT', idProofLast4: '4567', hasIdNumber: true, ...o,
});
const base = () => ({
  'GET /api/admin/privacy/retention-status': () => status(),
  'GET /api/admin/privacy/candidates': () => ({ items: [found()] }),
});

async function search(user: ReturnType<typeof userEvent.setup>, text = 'asha') {
  await user.type(screen.getByLabelText(/Name, reference, phone/), text);
  await user.click(screen.getByRole('button', { name: 'Search' }));
}

describe('PrivacyPage', () => {
  it('shows the retention status in plain words', async () => {
    mockFetch(base());
    renderAdmin(<PrivacyPage />);
    expect(await screen.findByText(/90 days after the exit/)).toBeInTheDocument();
    expect(screen.getByText('Candidates due now').nextSibling).toHaveTextContent('4');
    expect(screen.getByText('Already purged').nextSibling).toHaveTextContent('12');
    expect(screen.getByText('Last run').nextSibling).toHaveTextContent('No run recorded yet');
    expect(screen.getByText(/Asia\/Kolkata, nightly at 02:00/)).toBeInTheDocument();
    expect(screen.queryByText(/overdue for purging/)).not.toBeInTheDocument();
  });

  it('warns when candidates are overdue by more than two days and when the last run failed', async () => {
    mockFetch({ ...base(), 'GET /api/admin/privacy/retention-status': () => status({
      overdueMoreThan2Days: 3, nextRunPending: true, lastRun: { at: '2026-12-15T09:00:00Z', by: 'Retention job', details: { trigger: 'SCHEDULED', purged: 5, failed: 1, stoppedEarly: true } } }) });
    renderAdmin(<PrivacyPage />);
    expect(await screen.findByText(/3 candidates are overdue for purging by more than 2 days/)).toBeInTheDocument();
    expect(screen.getByText(/stopped early because of an error/)).toBeInTheDocument();
    expect(screen.getByText('Next scheduled run').nextSibling).toHaveTextContent('Due now');
    expect(screen.getByText('Last run').nextSibling).toHaveTextContent('by Retention job - purged 5, failed 1');
  });

  it('a failed status load shows an error with a retry', async () => {
    let n = 0;
    mockFetch({ 'GET /api/admin/privacy/retention-status': () => (++n === 1 ? fail(500, 'ERROR', 'Server exploded') : status()) });
    renderAdmin(<PrivacyPage />);
    expect(await screen.findByRole('alert')).toHaveTextContent('Server exploded');
    await userEvent.setup().click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByText(/90 days after the exit/)).toBeInTheDocument();
  });

  it('a dry run needs no confirmation, sends dryRun=true and shows what would happen', async () => {
    const calls = mockFetch({ ...base(), 'POST /api/admin/privacy/retention-run': () => ({ dryRun: true, candidatesDue: 4, purged: 0, failed: 0, stoppedEarly: false, auditRows: 7, orphanPhotos: 1, dueRefs: ['IV-1', 'IV-2'] }) });
    renderAdmin(<PrivacyPage />);
    await screen.findByText(/90 days after the exit/);
    await userEvent.setup().click(screen.getByRole('button', { name: 'Dry run' }));
    expect(await screen.findByText(/nothing was changed/)).toHaveTextContent('would purge 4 candidates');
    expect(screen.getByText(/First interviews: IV-1, IV-2/)).toBeInTheDocument();
    expect(calls.filter((c) => c.method === 'POST').map((c) => c.url)).toEqual(['/api/admin/privacy/retention-run?dryRun=true']);
  });

  it('running the purge asks first; cancelling sends nothing; confirming runs it, shows the counts and reloads the status', async () => {
    let runs = 0, statusCalls = 0;
    const calls = mockFetch({
      ...base(),
      'GET /api/admin/privacy/retention-status': () => { statusCalls++; return status(statusCalls > 1 ? { candidatesDue: 0, purgedTotal: 16 } : {}); },
      'POST /api/admin/privacy/retention-run': () => { runs++; return { dryRun: false, candidatesDue: 4, purged: 4, failed: 0, stoppedEarly: false, auditRows: 2, orphanPhotos: 0, dueRefs: [] }; },
    });
    const user = userEvent.setup();
    renderAdmin(<PrivacyPage />);
    await screen.findByText(/90 days after the exit/);
    await user.click(screen.getByRole('button', { name: 'Run purge now' }));
    const dialog = await screen.findByRole('dialog', { name: 'Run the purge now?' });
    expect(dialog).toHaveTextContent(/cannot be undone/);
    await user.click(within(dialog).getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    expect(runs).toBe(0);
    await user.click(screen.getByRole('button', { name: 'Run purge now' }));
    await user.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Run purge' }));
    expect(await screen.findByText(/Purge finished/)).toHaveTextContent('4 candidates purged');
    expect(runs).toBe(1);
    expect(calls.find((c) => c.method === 'POST')?.url).toBe('/api/admin/privacy/retention-run?dryRun=false');
    await waitFor(() => expect(screen.getByText('Already purged').nextSibling).toHaveTextContent('16'));
  });

  it('a refused run (another run in progress) is shown inside the dialog', async () => {
    mockFetch({ ...base(), 'POST /api/admin/privacy/retention-run': () => fail(409, 'RETENTION_RUNNING', 'A retention run is already in progress.') });
    const user = userEvent.setup();
    renderAdmin(<PrivacyPage />);
    await screen.findByText(/90 days after the exit/);
    await user.click(screen.getByRole('button', { name: 'Run purge now' }));
    await user.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Run purge' }));
    expect(await within(screen.getByRole('dialog')).findByRole('alert')).toHaveTextContent('already in progress');
  });

  it('search needs two characters, lists results without contact details and says when nothing matches', async () => {
    const calls = mockFetch({ ...base(), 'GET /api/admin/privacy/candidates': (c) => (c.url.includes('nobody') ? { items: [] } : { items: [found()] }) });
    const user = userEvent.setup();
    renderAdmin(<PrivacyPage />);
    await screen.findByText(/90 days after the exit/);
    const btn = screen.getByRole('button', { name: 'Search' });
    expect(btn).toBeDisabled();
    await user.type(screen.getByLabelText(/Name, reference, phone/), 'a');
    expect(btn).toBeDisabled();
    await user.type(screen.getByLabelText(/Name, reference, phone/), 'sha');
    expect(btn).toBeEnabled();
    await user.click(btn);
    const list = await screen.findByRole('list', { name: 'Search results' });
    expect(within(list).getByText('Asha Verma')).toBeInTheDocument();
    expect(list).toHaveTextContent('Passport ending 4567');
    expect(list).not.toHaveTextContent(/@|\b\d{10}\b/); // no email, no phone number
    expect(calls.some((c) => c.url === '/api/admin/privacy/candidates?q=asha')).toBe(true);
    await user.clear(screen.getByLabelText(/Name, reference, phone/));
    await user.type(screen.getByLabelText(/Name, reference, phone/), 'nobody');
    await user.click(btn);
    expect(await screen.findByText(/No candidate matches/)).toBeInTheDocument();
  });

  it('erasing needs a reason of 3+ characters, sends it, confirms and reloads', async () => {
    let item = found();
    const calls = mockFetch({
      ...base(),
      'GET /api/admin/privacy/candidates': () => ({ items: [item] }),
      'POST /api/admin/candidates/c1/erase': () => { item = found({ purged: true, canErase: false, name: 'Purged', hasIdNumber: false }); return { candidateId: 'c1', erased: true }; },
    });
    const user = userEvent.setup();
    renderAdmin(<PrivacyPage />);
    await screen.findByText(/90 days after the exit/);
    await search(user);
    await user.click(await screen.findByRole('button', { name: 'Erase IV-20261201-0001' }));
    const dialog = await screen.findByRole('dialog', { name: 'Erase IV-20261201-0001 now?' });
    expect(dialog).toHaveTextContent(/cannot be undone/);
    const confirm = within(dialog).getByRole('button', { name: 'Erase permanently' });
    expect(confirm).toBeDisabled();
    await user.type(within(dialog).getByLabelText(/Reason for the erasure/), 'ab');
    expect(confirm).toBeDisabled();
    await user.type(within(dialog).getByLabelText(/Reason for the erasure/), 'c  ');
    expect(confirm).toBeEnabled();
    await user.click(confirm);
    expect(await screen.findByText(/personal data of IV-20261201-0001 was erased/)).toBeInTheDocument();
    expect(calls.find((c) => c.method === 'POST')?.body).toEqual({ reason: 'abc' });
    const list = await screen.findByRole('list', { name: 'Search results' });
    await waitFor(() => expect(within(list).getByText('Already erased')).toBeInTheDocument());
    expect(within(list).queryByRole('button', { name: /Erase/ })).not.toBeInTheDocument();
  });

  it('a server refusal (candidate still inside) stays inside the erase dialog', async () => {
    mockFetch({ ...base(), 'POST /api/admin/candidates/c1/erase': () => fail(409, 'CANDIDATE_INSIDE', 'The candidate is still inside the building.') });
    const user = userEvent.setup();
    renderAdmin(<PrivacyPage />);
    await screen.findByText(/90 days after the exit/);
    await search(user);
    await user.click(await screen.findByRole('button', { name: 'Erase IV-20261201-0001' }));
    const dialog = await screen.findByRole('dialog');
    await user.type(within(dialog).getByLabelText(/Reason for the erasure/), 'asked by candidate');
    await user.click(within(dialog).getByRole('button', { name: 'Erase permanently' }));
    expect(await within(dialog).findByRole('alert')).toHaveTextContent('still inside the building');
    expect(screen.queryByText(/was erased/)).not.toBeInTheDocument();
  });

  it('candidates who are inside or already purged cannot be erased and say why', async () => {
    mockFetch({ ...base(), 'GET /api/admin/privacy/candidates': () => ({ items: [
      found({ candidateId: 'c2', ref: 'IV-INSIDE', status: 'IN_INTERVIEW', canErase: false, exitedAt: undefined }),
      found({ candidateId: 'c3', ref: 'IV-GONE', name: 'Purged', purged: true, canErase: false, hasIdNumber: false }),
    ] }) });
    const user = userEvent.setup();
    renderAdmin(<PrivacyPage />);
    await screen.findByText(/90 days after the exit/);
    await search(user);
    const list = await screen.findByRole('list', { name: 'Search results' });
    expect(within(list).getByText('Still inside the building')).toBeInTheDocument();
    expect(within(list).getByText('Already erased')).toBeInTheDocument();
    expect(within(list).queryByRole('button', { name: /Erase/ })).not.toBeInTheDocument();
    expect(within(list).getAllByRole('button', { name: /Show ID number/ })).toHaveLength(1); // not for the purged one
  });

  it('the ID number is fetched only after the warning is accepted, shown once, and gone after closing', async () => {
    const calls = mockFetch({ ...base(), 'GET /api/admin/candidates/c1/id-number': () => ({ idProofType: 'PASSPORT', idNumber: 'P1234567-Q' }) });
    const user = userEvent.setup();
    renderAdmin(<PrivacyPage />);
    await screen.findByText(/90 days after the exit/);
    await search(user);
    await user.click(await screen.findByRole('button', { name: 'Show ID number for IV-20261201-0001' }));
    const dialog = await screen.findByRole('dialog', { name: 'ID number of IV-20261201-0001' });
    expect(dialog).toHaveTextContent(/recorded in the audit log/);
    expect(calls.some((c) => c.url.includes('/id-number'))).toBe(false);
    expect(screen.queryByText('P1234567-Q')).not.toBeInTheDocument();
    await user.click(within(dialog).getByRole('button', { name: 'Show number' }));
    expect(await screen.findByTestId('id-number')).toHaveTextContent('P1234567-Q');
    expect(calls.filter((c) => c.url.includes('/id-number'))).toHaveLength(1);
    await user.click(within(dialog).getByRole('button', { name: 'Close' }));
    await waitFor(() => expect(screen.queryByText('P1234567-Q')).not.toBeInTheDocument());
    // asking again fetches (and so audits) again
    await user.click(await screen.findByRole('button', { name: 'Show ID number for IV-20261201-0001' }));
    await user.click(await screen.findByRole('button', { name: 'Show number' }));
    await screen.findByTestId('id-number');
    expect(calls.filter((c) => c.url.includes('/id-number'))).toHaveLength(2);
  });

  it('a failed reveal shows the error and no number', async () => {
    mockFetch({ ...base(), 'GET /api/admin/candidates/c1/id-number': () => fail(404, 'NOT_FOUND', 'ID number not found') });
    const user = userEvent.setup();
    renderAdmin(<PrivacyPage />);
    await screen.findByText(/90 days after the exit/);
    await search(user);
    await user.click(await screen.findByRole('button', { name: /Show ID number/ }));
    await user.click(await screen.findByRole('button', { name: 'Show number' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('ID number not found');
    expect(screen.queryByTestId('id-number')).not.toBeInTheDocument();
  });
});
