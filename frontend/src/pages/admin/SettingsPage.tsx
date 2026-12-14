import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  Alert, Box, Button, Chip, CircularProgress, FormControlLabel, FormHelperText, MenuItem, Paper, Stack, Switch, TextField, Typography,
} from '@mui/material';
import RestartAltIcon from '@mui/icons-material/RestartAlt';
import WarningAmberIcon from '@mui/icons-material/WarningAmber';
import { api } from '../../api';
import ErrorNote from '../../components/ErrorNote';
import { SETTING_GROUPS, SETTING_TEXT, validateSetting, type SettingInfo } from './settingsMeta';

const MIN_TARGET = { minHeight: 44, minWidth: 44 };
const serverValue = (s: SettingInfo) => (s.value ?? s.default).trim();

function SettingField({ s, current, error, onChange }: { s: SettingInfo; current: string; error: string; onChange: (v: string) => void }) {
  const text = SETTING_TEXT[s.key] ?? { label: s.key, help: '' };
  const label = text.unit ? `${text.label} (${text.unit})` : text.label;
  const range = s.type === 'INT' && s.min !== undefined ? ` Allowed ${s.min} to ${s.max}.` : '';
  const help = `${text.help}${range} Default: ${s.type === 'BOOL' ? (s.default === 'true' ? 'on' : 'off') : s.default || 'none'}.`;
  const isDefault = current.trim() === s.default;
  const helpId = `help-${s.key}`;

  let control;
  switch (s.type) {
    case 'BOOL':
      control = (
        <Box>
          <FormControlLabel label={label} control={<Switch checked={current === 'true'} onChange={(e) => onChange(e.target.checked ? 'true' : 'false')} inputProps={{ role: 'switch', 'aria-describedby': helpId }} />} />
          <FormHelperText id={helpId} error={!!error}>{error || help}</FormHelperText>
        </Box>
      );
      break;
    case 'ENUM':
      control = (
        <TextField label={label} select value={current} onChange={(e) => onChange(e.target.value)} helperText={error || help} error={!!error} sx={{ minWidth: 240 }}
          FormHelperTextProps={{ id: helpId }} inputProps={{ 'aria-describedby': helpId }}>
          {(s.allowed ?? []).map((a) => <MenuItem key={a} value={a}>{a}</MenuItem>)}
        </TextField>
      );
      break;
    case 'INT':
      control = (
        <TextField label={label} type="number" value={current} onChange={(e) => onChange(e.target.value)} helperText={error || help} error={!!error}
          inputProps={{ min: s.min, max: s.max, step: 1, inputMode: 'numeric', 'aria-describedby': helpId }} FormHelperTextProps={{ id: helpId }} sx={{ width: 320, maxWidth: '100%' }} />
      );
      break;
    case 'TIME':
      control = (
        <TextField label={label} type="time" value={current} onChange={(e) => onChange(e.target.value)} helperText={error || help} error={!!error}
          InputLabelProps={{ shrink: true }} inputProps={{ 'aria-describedby': helpId }} FormHelperTextProps={{ id: helpId }} sx={{ width: 320, maxWidth: '100%' }} />
      );
      break;
    default: // TZ, EMAILS
      control = (
        <TextField label={label} value={current} onChange={(e) => onChange(e.target.value)} helperText={error || help} error={!!error}
          multiline={s.type === 'EMAILS'} minRows={s.type === 'EMAILS' ? 2 : undefined} fullWidth
          inputProps={{ 'aria-describedby': helpId }} FormHelperTextProps={{ id: helpId }} sx={{ maxWidth: 560 }} />
      );
  }

  return (
    <Box sx={{ display: 'flex', gap: 1, alignItems: 'flex-start', flexWrap: 'wrap' }}>
      {control}
      <Button size="small" startIcon={<RestartAltIcon />} onClick={() => onChange(s.default)} disabled={isDefault} sx={{ ...MIN_TARGET, mt: s.type === 'BOOL' ? 0 : 1 }}
        aria-label={`Reset ${text.label} to default`}>Reset to default</Button>
    </Box>
  );
}

export default function SettingsPage() {
  const qc = useQueryClient();
  const settings = useQuery({ queryKey: ['admin-settings'], queryFn: () => api<SettingInfo[]>('GET', '/api/admin/settings') });
  const [draft, setDraft] = useState<Record<string, string>>({});
  const [showErrors, setShowErrors] = useState(false);
  const [saved, setSaved] = useState(false);

  const save = useMutation({
    mutationFn: (values: Record<string, string>) => api<SettingInfo[]>('PUT', '/api/admin/settings', { values }),
    onSuccess: (data) => { qc.setQueryData(['admin-settings'], data); setDraft({}); setShowErrors(false); setSaved(true); },
  });

  if (settings.isPending) return <Box sx={{ display: 'flex', justifyContent: 'center', p: 4 }}><CircularProgress aria-label="Loading settings" /></Box>;
  if (settings.isError) return <ErrorNote error={settings.error} onRetry={() => settings.refetch()} />;

  const list = settings.data;
  const byKey = new Map(list.map((s) => [s.key, s]));
  const current = (s: SettingInfo) => draft[s.key] ?? serverValue(s);
  const isDirty = (s: SettingInfo) => draft[s.key] !== undefined && draft[s.key].trim() !== serverValue(s);

  const errors: Record<string, string> = {};
  for (const s of list) if (isDirty(s)) errors[s.key] = validateSetting(s, current(s));
  // cross-field rule enforced by the server as well
  const maxRem = byKey.get('max_reminders'); const escal = byKey.get('escalate_after_reminders');
  if (maxRem && escal && !errors.max_reminders && !errors.escalate_after_reminders && (isDirty(maxRem) || isDirty(escal))) {
    if (Number(current(escal)) > Number(current(maxRem))) errors.escalate_after_reminders = `Must not be greater than the maximum reminders (${current(maxRem)}).`;
  }
  const dirtyKeys = list.filter(isDirty).map((s) => s.key);
  const errorKeys = Object.keys(errors).filter((k) => errors[k]);

  const change = (s: SettingInfo, v: string) => { setDraft((d) => ({ ...d, [s.key]: v })); setSaved(false); save.reset(); };
  const submit = (e: React.FormEvent) => {
    e.preventDefault();
    setShowErrors(true);
    if (dirtyKeys.length === 0 || errorKeys.length > 0) return;
    save.mutate(Object.fromEntries(dirtyKeys.map((k) => [k, current(byKey.get(k)!).trim()])));
  };

  const known = new Set(SETTING_GROUPS.flatMap((g) => g.keys));
  const other = list.filter((s) => !known.has(s.key)).map((s) => s.key);
  const groups = other.length ? [...SETTING_GROUPS, { title: 'Other', keys: other }] : SETTING_GROUPS;
  const maxExt = byKey.get('max_extensions');

  return (
    <Box component="form" onSubmit={submit} noValidate aria-label="Settings">
      <Stack spacing={3}>
        <Typography variant="h5" component="h1">Settings</Typography>
        {saved && <Alert severity="success" role="status" onClose={() => setSaved(false)}>Settings saved.</Alert>}
        {save.error && <ErrorNote error={save.error} />}
        {showErrors && errorKeys.length > 0 && (
          <Alert severity="error" role="alert">Fix the highlighted fields before saving: {errorKeys.map((k) => SETTING_TEXT[k]?.label ?? k).join(', ')}.</Alert>
        )}

        {groups.map((g) => (
          <Paper key={g.title} variant="outlined" sx={{ p: 2 }} component="section" aria-labelledby={`g-${g.title.replace(/\W+/g, '-')}`}>
            <Typography variant="h6" component="h2" id={`g-${g.title.replace(/\W+/g, '-')}`} sx={{ mb: 2 }}>{g.title}</Typography>
            <Stack spacing={3}>
              {g.keys.map((k) => {
                const s = byKey.get(k);
                if (!s) return null;
                return (
                  <Box key={k}>
                    <SettingField s={s} current={current(s)} error={errors[k] ?? ''} onChange={(v) => change(s, v)} />
                    {k === 'max_extensions' && maxExt && current(maxExt).trim() === '0' && (
                      <Alert severity="warning" icon={<WarningAmberIcon />} sx={{ mt: 1, maxWidth: 560 }}>
                        With 0 extensions the first deadline terminates the interview directly: the guard cannot extend it.
                      </Alert>
                    )}
                    {isDirty(s) && <Chip size="small" label="Changed" sx={{ mt: 0.5 }} />}
                  </Box>
                );
              })}
            </Stack>
          </Paper>
        ))}

        <Box sx={{ display: 'flex', gap: 2, position: 'sticky', bottom: 0, zIndex: 2, py: 1.5, px: 1, borderTop: 1, borderColor: 'divider', bgcolor: 'background.paper', alignItems: 'center', flexWrap: 'wrap' }}>
          <Button type="submit" variant="contained" disabled={dirtyKeys.length === 0 || save.isPending} sx={MIN_TARGET}>Save changes</Button>
          <Button onClick={() => { setDraft({}); setShowErrors(false); save.reset(); }} disabled={dirtyKeys.length === 0 || save.isPending} sx={MIN_TARGET}>Discard changes</Button>
          <Typography variant="body2" color="text.secondary" aria-live="polite">{dirtyKeys.length === 0 ? 'No unsaved changes.' : `${dirtyKeys.length} unsaved change${dirtyKeys.length === 1 ? '' : 's'}.`}</Typography>
        </Box>
      </Stack>
    </Box>
  );
}
