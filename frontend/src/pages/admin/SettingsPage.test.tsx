import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import SettingsPage from './SettingsPage';
import { fail, mockFetch, renderAdmin } from './adminTestUtils';

const settings = () => [
  { key: 'default_interview_minutes', type: 'INT', value: '60', default: '60', min: 5, max: 480 },
  { key: 'max_extensions', type: 'INT', value: '2', default: '2', min: 0, max: 5 },
  { key: 'max_reminders', type: 'INT', value: '5', default: '5', min: 1, max: 20 },
  { key: 'escalate_after_reminders', type: 'INT', value: '3', default: '3', min: 1, max: 20 },
  { key: 'notify_admin_on_terminate', type: 'BOOL', value: 'true', default: 'true' },
  { key: 'room_double_booking', type: 'ENUM', value: 'WARN', default: 'WARN', allowed: ['WARN', 'BLOCK'] },
  { key: 'eod_close_time', type: 'TIME', value: '23:30', default: '23:30' },
  { key: 'company_timezone', type: 'TZ', value: 'Asia/Kolkata', default: 'Asia/Kolkata' },
  { key: 'escalation_emails', type: 'EMAILS', value: '', default: '' },
  { key: 'retention_days', type: 'INT', value: '90', default: '90', min: 7, max: 730 },
  { key: 'brand_new_key', type: 'INT', value: '1', default: '1', min: 0, max: 9 },
];

async function setNumber(label: RegExp, value: string) {
  const field = await screen.findByLabelText(label);
  await userEvent.clear(field);
  await userEvent.type(field, value);
}

describe('SettingsPage', () => {
  it('groups settings with human labels, and falls back to the key for unknown settings', async () => {
    mockFetch({ 'GET /api/admin/settings': settings });
    renderAdmin(<SettingsPage />);
    expect(await screen.findByRole('heading', { name: 'Interview time & extensions' })).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'Alerts & escalation' })).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'Day & timezone' })).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'Privacy & sessions' })).toBeInTheDocument();
    expect(screen.getByLabelText(/^Default interview length/)).toHaveValue(60);
    expect(screen.getByLabelText(/^brand_new_key/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Save changes' })).toBeDisabled();
  });

  it('sends only the changed keys', async () => {
    const calls = mockFetch({ 'GET /api/admin/settings': settings, 'PUT /api/admin/settings': () => settings() });
    renderAdmin(<SettingsPage />);
    await setNumber(/^Default interview length/, '45');
    await userEvent.click(screen.getByRole('switch', { name: /Tell admins/ }));
    await userEvent.click(screen.getByRole('button', { name: 'Save changes' }));
    expect(await screen.findByText('Settings saved.')).toBeInTheDocument();
    const put = calls.find((c) => c.method === 'PUT')!;
    expect(put.body).toEqual({ values: { default_interview_minutes: '45', notify_admin_on_terminate: 'false' } });
  });

  it('an out-of-range value blocks saving and nothing is sent', async () => {
    const calls = mockFetch({ 'GET /api/admin/settings': settings });
    renderAdmin(<SettingsPage />);
    await setNumber(/^Default interview length/, '1000');
    expect(await screen.findByText('Must be between 5 and 480.')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Save changes' }));
    expect(await screen.findByRole('alert')).toHaveTextContent(/Fix the highlighted fields/);
    expect(calls.some((c) => c.method === 'PUT')).toBe(false);
  });

  it('blocks escalate-after greater than max reminders (cross-field rule)', async () => {
    const calls = mockFetch({ 'GET /api/admin/settings': settings });
    renderAdmin(<SettingsPage />);
    await setNumber(/^Escalate after reminders/, '9');
    await userEvent.click(screen.getByRole('button', { name: 'Save changes' }));
    expect(await screen.findByText(/Must not be greater than the maximum reminders \(5\)/)).toBeInTheDocument();
    expect(calls.some((c) => c.method === 'PUT')).toBe(false);
  });

  it('reset to default restores the default and clears the dirty state; max_extensions=0 warns', async () => {
    mockFetch({ 'GET /api/admin/settings': () => settings().map((s) => (s.key === 'retention_days' ? { ...s, value: '30' } : s)) });
    renderAdmin(<SettingsPage />);
    const retention = await screen.findByLabelText(/^Keep candidate data for/);
    expect(retention).toHaveValue(30);
    await userEvent.click(screen.getByRole('button', { name: 'Reset Keep candidate data for to default' }));
    expect(retention).toHaveValue(90);
    expect(screen.getByText('1 unsaved change.')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Discard changes' }));
    expect(screen.getByLabelText(/^Keep candidate data for/)).toHaveValue(30);

    expect(screen.queryByText(/first deadline terminates the interview directly/)).toBeNull();
    await setNumber(/^Maximum extensions per interview/, '0');
    expect(screen.getByText(/first deadline terminates the interview directly/)).toBeInTheDocument();
  });

  it('shows the server 400 VALIDATION_FAILED message and keeps the edits', async () => {
    mockFetch({
      'GET /api/admin/settings': settings,
      'PUT /api/admin/settings': () => fail(400, 'VALIDATION_FAILED', 'Some settings are invalid: {eod_close_time=Invalid value.}'),
    });
    renderAdmin(<SettingsPage />);
    await setNumber(/^Default interview length/, '50');
    await userEvent.click(screen.getByRole('button', { name: 'Save changes' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Some settings are invalid: {eod_close_time=Invalid value.}');
    expect(screen.getByLabelText(/^Default interview length/)).toHaveValue(50);
    await waitFor(() => expect(screen.getByRole('button', { name: 'Save changes' })).toBeEnabled());
  });

  it('validates e-mail lists and enum selection can be changed', async () => {
    const calls = mockFetch({ 'GET /api/admin/settings': settings, 'PUT /api/admin/settings': () => settings() });
    renderAdmin(<SettingsPage />);
    const emails = await screen.findByLabelText(/^Escalation email addresses/);
    await userEvent.type(emails, 'boss@x.io, nope');
    expect(await screen.findByText('"nope" is not a valid email address.')).toBeInTheDocument();
    await userEvent.clear(emails);
    await userEvent.type(emails, 'boss@x.io, cto@x.io');
    await userEvent.click(screen.getByRole('combobox', { name: /Room already in use/ }));
    await userEvent.click(within(await screen.findByRole('listbox')).getByRole('option', { name: 'BLOCK' }));
    await userEvent.click(screen.getByRole('button', { name: 'Save changes' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'PUT')?.body).toEqual({ values: { escalation_emails: 'boss@x.io, cto@x.io', room_double_booking: 'BLOCK' } }));
  });

  it('shows a load error', async () => {
    mockFetch({ 'GET /api/admin/settings': () => fail(403, 'FORBIDDEN', 'You are not allowed to do that.') });
    renderAdmin(<SettingsPage />);
    expect(await screen.findByRole('alert')).toHaveTextContent('You are not allowed to do that.');
  });
});
