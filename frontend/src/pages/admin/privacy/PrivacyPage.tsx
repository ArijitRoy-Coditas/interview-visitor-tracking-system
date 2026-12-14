import { useState, type FormEvent } from 'react';
import { Link as RouterLink } from 'react-router-dom';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Alert, Box, Button, Chip, CircularProgress, Dialog, DialogActions, DialogContent, DialogTitle, Link, Paper, Stack, TextField, Typography } from '@mui/material';
import DeleteForeverIcon from '@mui/icons-material/DeleteForever';
import PlayArrowIcon from '@mui/icons-material/PlayArrow';
import SearchIcon from '@mui/icons-material/Search';
import VisibilityIcon from '@mui/icons-material/Visibility';
import WarningAmberIcon from '@mui/icons-material/WarningAmber';
import { api } from '../../../api';
import ConfirmDialog from '../../../components/ConfirmDialog';
import ErrorNote from '../../../components/ErrorNote';
import { dateTime } from '../../../format';
import NoteDialog from '../dashboard/NoteDialog';

interface RetentionStatus {
  retentionDays: number; auditRetentionDays: number; timeZone: string; cutoff: string; nextRunAt: string; nextRunPending: boolean;
  candidatesDue: number; overdueMoreThan2Days: number; purgedTotal: number; auditRowsDue: number; orphanPhotos: number; insideNow: number;
  lastRun?: { at: string; by: string; details?: { trigger?: string; purged?: number; failed?: number; stoppedEarly?: boolean; auditRowsDeleted?: number; orphanPhotosDeleted?: number } };
}
interface RunResult {
  dryRun: boolean; candidatesDue: number; purged: number; failed: number; stoppedEarly: boolean; auditRows: number; orphanPhotos: number; dueRefs: string[];
}
interface Found {
  candidateId: string; interviewId: string; ref: string; name: string; position: string; status: string; exitedAt?: string; purged: boolean;
  canErase: boolean; idProofType?: string; idProofLast4?: string; hasIdNumber: boolean;
}

const BTN = { minHeight: 44 };
const ID_LABEL: Record<string, string> = {
  AADHAAR: 'Aadhaar', PAN: 'PAN', PASSPORT: 'Passport', DRIVING_LICENCE: 'Driving licence', VOTER_ID: 'Voter ID', COMPANY_ID: 'Company ID', OTHER: 'Other ID',
};

function Fact({ label, children }: { label: string; children: React.ReactNode }) {
  return <><dt>{label}</dt><dd>{children}</dd></>;
}

function whyNotErasable(c: Found): string | null {
  if (c.purged) return 'Already erased';
  if (!c.canErase) return 'Still inside the building';
  return null;
}

export default function PrivacyPage() {
  const qc = useQueryClient();
  const status = useQuery({ queryKey: ['admin-privacy-status'], queryFn: () => api<RetentionStatus>('GET', '/api/admin/privacy/retention-status') });
  const [notice, setNotice] = useState<string | null>(null);
  const [runResult, setRunResult] = useState<RunResult | null>(null);
  const [confirmRun, setConfirmRun] = useState(false);

  const dry = useMutation({
    mutationFn: () => api<RunResult>('POST', '/api/admin/privacy/retention-run?dryRun=true'),
    onSuccess: (r) => { setNotice(null); setRunResult(r); },
  });
  const run = useMutation({
    mutationFn: () => api<RunResult>('POST', '/api/admin/privacy/retention-run?dryRun=false'),
    onSuccess: (r) => { setConfirmRun(false); setRunResult(r); setNotice(null); qc.invalidateQueries({ queryKey: ['admin-privacy-status'] }); qc.invalidateQueries({ queryKey: ['admin-privacy-search'] }); },
  });

  // ---- candidate search / erase / reveal ----
  const [typed, setTyped] = useState('');
  const [term, setTerm] = useState('');
  const search = useQuery({
    queryKey: ['admin-privacy-search', term], enabled: term.length >= 2,
    queryFn: () => api<{ items: Found[] }>('GET', `/api/admin/privacy/candidates?q=${encodeURIComponent(term)}`),
  });
  const [toErase, setToErase] = useState<Found | null>(null);
  const erase = useMutation({
    mutationFn: (v: { id: string; reason: string }) => api('POST', `/api/admin/candidates/${v.id}/erase`, { reason: v.reason }),
    onSuccess: () => {
      const who = toErase?.ref;
      setToErase(null); setRunResult(null);
      setNotice(`The personal data of ${who} was erased. The interview still counts in the statistics.`);
      qc.invalidateQueries({ queryKey: ['admin-privacy-search'] });
      qc.invalidateQueries({ queryKey: ['admin-privacy-status'] });
    },
  });
  const [toReveal, setToReveal] = useState<Found | null>(null);
  const [revealed, setRevealed] = useState<{ idProofType?: string; idNumber: string } | null>(null);
  const reveal = useMutation({
    mutationFn: (c: Found) => api<{ idProofType?: string; idNumber: string }>('GET', `/api/admin/candidates/${c.candidateId}/id-number`),
    onSuccess: (r) => setRevealed(r),
  });
  const closeReveal = () => { setToReveal(null); setRevealed(null); reveal.reset(); };

  const submit = (e: FormEvent) => { e.preventDefault(); const t = typed.trim(); if (t.length >= 2) setTerm(t); };
  const s = status.data;
  const tz = s?.timeZone;
  const lastDetails = s?.lastRun?.details;

  return (
    <Stack spacing={3}>
      <Typography variant="h4" component="h1">Privacy and retention</Typography>
      {notice && <Alert severity="success" role="status" onClose={() => setNotice(null)}>{notice}</Alert>}

      <Paper component="section" aria-labelledby="ret-h" variant="outlined" sx={{ p: 2 }}>
        <Typography id="ret-h" variant="h6" component="h2" gutterBottom>Retention status</Typography>
        {status.isPending && <Box sx={{ p: 2, display: 'flex', justifyContent: 'center' }}><CircularProgress aria-label="Loading retention status" /></Box>}
        {status.isError && <ErrorNote error={status.error} onRetry={() => status.refetch()} />}
        {s && (
          <Stack spacing={2}>
            <Box component="dl" sx={{ m: 0, display: 'grid', gridTemplateColumns: 'max-content 1fr', columnGap: 3, rowGap: 0.75, '& dt': { fontWeight: 700 }, '& dd': { m: 0, wordBreak: 'break-word' } }}>
              <Fact label="Candidate data is kept for">
                {s.retentionDays} days after the exit (change it in <Link component={RouterLink} to="/admin/settings">Settings</Link>)
              </Fact>
              <Fact label="Purge cut-off">Interviews that exited before {dateTime(s.cutoff, tz, { year: true })}</Fact>
              <Fact label="Next scheduled run">{s.nextRunPending ? 'Due now (runs within a minute)' : dateTime(s.nextRunAt, tz, { year: true })} <Typography component="span" variant="body2" color="text.secondary">({tz}, nightly at 02:00)</Typography></Fact>
              <Fact label="Last run">
                {s.lastRun
                  ? `${dateTime(s.lastRun.at, tz, { year: true })} by ${s.lastRun.by} - purged ${lastDetails?.purged ?? 0}, failed ${lastDetails?.failed ?? 0}`
                  : 'No run recorded yet'}
              </Fact>
              <Fact label="Candidates due now">{s.candidatesDue}</Fact>
              <Fact label="Already purged">{s.purgedTotal}</Fact>
              <Fact label="Audit entries due for deletion">{s.auditRowsDue} <Typography component="span" variant="body2" color="text.secondary">(older than {s.auditRetentionDays} days)</Typography></Fact>
              <Fact label="Orphan photo objects">{s.orphanPhotos}</Fact>
            </Box>
            {s.overdueMoreThan2Days > 0 && (
              <Alert severity="warning" icon={<WarningAmberIcon />}>
                {s.overdueMoreThan2Days} candidate{s.overdueMoreThan2Days === 1 ? ' is' : 's are'} overdue for purging by more than 2 days. Check the last run above, then run the purge now.
              </Alert>
            )}
            {lastDetails?.failed ? <Alert severity="error">The last run stopped early because of an error. The next run continues where it stopped; see the server log.</Alert> : null}
            <Box sx={{ display: 'flex', gap: 1.5, flexWrap: 'wrap' }}>
              <Button variant="outlined" startIcon={<SearchIcon />} onClick={() => dry.mutate()} disabled={dry.isPending} sx={BTN}>Dry run</Button>
              <Button variant="contained" color="error" startIcon={<PlayArrowIcon />} onClick={() => { run.reset(); setConfirmRun(true); }} sx={BTN}>Run purge now</Button>
            </Box>
            <ErrorNote error={dry.error} />
            {runResult && (
              <Alert severity={runResult.failed ? 'error' : 'info'} role="status">
                {runResult.dryRun
                  ? <>Dry run: nothing was changed. A run now would purge <b>{runResult.candidatesDue}</b> candidate{runResult.candidatesDue === 1 ? '' : 's'}, delete {runResult.auditRows} audit entr{runResult.auditRows === 1 ? 'y' : 'ies'} and {runResult.orphanPhotos} orphan photo{runResult.orphanPhotos === 1 ? '' : 's'}.
                      {runResult.dueRefs.length > 0 && <> First interviews: {runResult.dueRefs.join(', ')}.</>}</>
                  : <>Purge finished: <b>{runResult.purged}</b> candidate{runResult.purged === 1 ? '' : 's'} purged, {runResult.failed} failed{runResult.stoppedEarly ? ' (the run stopped at the error)' : ''}, {runResult.auditRows} audit entr{runResult.auditRows === 1 ? 'y' : 'ies'} deleted, {runResult.orphanPhotos} orphan photo{runResult.orphanPhotos === 1 ? '' : 's'} deleted.</>}
              </Alert>
            )}
          </Stack>
        )}
      </Paper>

      <Paper component="section" aria-labelledby="erase-h" variant="outlined" sx={{ p: 2 }}>
        <Typography id="erase-h" variant="h6" component="h2" gutterBottom>Erase a candidate or reveal an ID number</Typography>
        <Typography variant="body2" color="text.secondary" sx={{ mb: 2 }}>
          Erasing removes the photo, name, phone, email and ID proof immediately, after the candidate has left. It cannot be undone; the interview itself stays in the statistics.
          Every erasure and every ID-number view is recorded in the <Link component={RouterLink} to="/admin/audit">audit log</Link>.
        </Typography>
        <Box component="form" onSubmit={submit} role="search" sx={{ display: 'flex', gap: 1.5, flexWrap: 'wrap', alignItems: 'flex-start' }}>
          <TextField label="Name, reference, phone, email or position" value={typed} onChange={(e) => setTyped(e.target.value)} sx={{ flex: '1 1 260px' }}
            helperText="At least 2 characters" inputProps={{ maxLength: 100 }} />
          <Button type="submit" variant="contained" startIcon={<SearchIcon />} disabled={typed.trim().length < 2} sx={{ ...BTN, mt: '4px' }}>Search</Button>
        </Box>
        <Box sx={{ mt: 2 }}>
          {search.isFetching && <CircularProgress size={24} aria-label="Searching" />}
          <ErrorNote error={search.error} />
          {search.data && search.data.items.length === 0 && !search.isFetching && <Typography role="status">No candidate matches “{term}”.</Typography>}
          {search.data && search.data.items.length > 0 && (
            <Box component="ul" aria-label="Search results" sx={{ listStyle: 'none', p: 0, m: 0, display: 'grid', gap: 1.5 }}>
              {search.data.items.map((c) => {
                const why = whyNotErasable(c);
                return (
                  <Paper component="li" key={c.candidateId} variant="outlined" sx={{ p: 1.5, display: 'flex', gap: 1.5, flexWrap: 'wrap', alignItems: 'center' }}>
                    <Box sx={{ flex: '1 1 240px', minWidth: 0 }}>
                      <Typography sx={{ fontWeight: 700, wordBreak: 'break-word' }}>{c.name} <Typography component="span" color="text.secondary">· {c.ref}</Typography></Typography>
                      <Typography variant="body2" color="text.secondary">
                        {c.position} · {c.exitedAt ? `exited ${dateTime(c.exitedAt, s?.timeZone, { year: true })}` : 'still inside'}
                        {c.hasIdNumber && <> · {ID_LABEL[c.idProofType ?? ''] ?? 'ID'} ending {c.idProofLast4}</>}
                      </Typography>
                      {c.purged && <Chip size="small" label="Purged" sx={{ mt: 0.5 }} />}
                    </Box>
                    <Box sx={{ display: 'flex', gap: 1, flexWrap: 'wrap', alignItems: 'center' }}>
                      {c.hasIdNumber && !c.purged && (
                        <Button variant="outlined" startIcon={<VisibilityIcon />} sx={BTN} onClick={() => { reveal.reset(); setToReveal(c); }}>Show ID number<span style={SR}> for {c.ref}</span></Button>
                      )}
                      {why
                        ? <Typography variant="body2" color="text.secondary">{why}</Typography>
                        : <Button variant="outlined" color="error" startIcon={<DeleteForeverIcon />} sx={BTN} onClick={() => { erase.reset(); setToErase(c); }}>Erase<span style={SR}> {c.ref}</span></Button>}
                    </Box>
                  </Paper>
                );
              })}
            </Box>
          )}
        </Box>
      </Paper>

      <ConfirmDialog open={confirmRun} title="Run the purge now?" confirmLabel="Run purge" danger busy={run.isPending} error={run.error}
        onConfirm={() => run.mutate()} onClose={() => setConfirmRun(false)}>
        This permanently deletes the photo and personal data of every candidate who exited more than {s?.retentionDays ?? 'the retention'} days ago
        ({s ? s.candidatesDue : '…'} due now), plus audit entries and orphan photos past their limits. It cannot be undone. Try a dry run first if you are unsure.
      </ConfirmDialog>

      <NoteDialog open={!!toErase} title={`Erase ${toErase?.ref ?? ''} now?`} noteLabel="Reason for the erasure" confirmLabel="Erase permanently" danger minLength={3}
        busy={erase.isPending} error={erase.error} onConfirm={(reason) => toErase && erase.mutate({ id: toErase.candidateId, reason })} onClose={() => setToErase(null)}>
        The photo, name, phone, email and ID number of <b>{toErase?.name}</b> are deleted now. This cannot be undone. The interview ({toErase?.ref}) stays in reports without personal data.
      </NoteDialog>

      <Dialog open={!!toReveal} onClose={closeReveal} aria-labelledby="reveal-title" maxWidth="xs" fullWidth>
        <DialogTitle id="reveal-title">ID number of {toReveal?.ref}</DialogTitle>
        <DialogContent>
          {!revealed ? (
            <>
              <Typography>Showing the full ID number is recorded in the audit log with your name. Only do this when you need it.</Typography>
              <Box sx={{ mt: 2 }}><ErrorNote error={reveal.error} /></Box>
            </>
          ) : (
            <Box role="status">
              <Typography variant="body2" color="text.secondary">{ID_LABEL[revealed.idProofType ?? ''] ?? 'ID number'}</Typography>
              <Typography component="p" sx={{ fontFamily: 'monospace', fontSize: 22, fontWeight: 700, wordBreak: 'break-all' }} data-testid="id-number">{revealed.idNumber}</Typography>
              <Typography variant="body2" color="text.secondary">This view was recorded. Closing this window removes the number from the screen.</Typography>
            </Box>
          )}
        </DialogContent>
        <DialogActions sx={{ px: 3, pb: 2 }}>
          <Button onClick={closeReveal} sx={BTN}>{revealed ? 'Close' : 'Cancel'}</Button>
          {!revealed && <Button variant="contained" onClick={() => toReveal && reveal.mutate(toReveal)} disabled={reveal.isPending} sx={BTN}>Show number</Button>}
        </DialogActions>
      </Dialog>
    </Stack>
  );
}

/** Screen-reader-only text (a real pixel size: see the MUI `width: 1` lesson in progress.md). */
const SR: React.CSSProperties = { position: 'absolute', width: '1px', height: '1px', overflow: 'hidden', clip: 'rect(0 0 0 0)', whiteSpace: 'nowrap' };
