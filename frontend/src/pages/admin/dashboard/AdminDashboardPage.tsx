import { useEffect, useRef, type SyntheticEvent } from 'react';
import { useSearchParams } from 'react-router-dom';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Alert, Box, CircularProgress, MenuItem, Stack, Tab, Tabs, TextField, Typography } from '@mui/material';
import { api } from '../../../api';
import ErrorNote from '../../../components/ErrorNote';
import PagingBar from '../../../components/PagingBar';
import { useLiveListener } from '../../../live/LiveContext';
import type { InterviewCard } from '../../../types';
import { usePublicSettings } from '../../guard/guardData';
import { DEFAULT_SORT, PAGE_SIZE, REVIEW_DAYS, nextSort, rangeError, readPage, readSort, tableQuery, withParams, type SortField } from './adminFilters';
import type { Paged, ReviewItem } from './adminTypes';
import FilterBar from './FilterBar';
import InterviewDrawer from './InterviewDrawer';
import InterviewRowsTable from './InterviewRowsTable';
import KpiTiles from './KpiTiles';

/** A burst of events (one check-in sends several) becomes one reload of the Admin snapshots. */
function useAdminLiveRefresh() {
  const qc = useQueryClient();
  const timer = useRef<ReturnType<typeof setTimeout>>();
  useLiveListener((e) => {
    if (e.type === 'resync' || timer.current) return; // resync: the live hook reloads every ['live', ...] query itself
    timer.current = setTimeout(() => {
      timer.current = undefined;
      void qc.invalidateQueries({ queryKey: ['live', 'admin'] });
      void qc.invalidateQueries({ queryKey: ['admin'] });
    }, 400);
  });
  useEffect(() => () => { if (timer.current) clearTimeout(timer.current); }, []);
}

export default function AdminDashboardPage() {
  const [params, setParams] = useSearchParams();
  const tab = params.get('tab') === 'review' ? 'review' : 'all';
  const openId = params.get('iv');
  const timeZone = usePublicSettings().data?.companyTimezone;
  useAdminLiveRefresh();

  const change = (changes: Record<string, string>) => setParams(withParams(params, changes), { replace: true });
  const page = readPage(params);
  const sort = readSort(params);
  const days = REVIEW_DAYS.includes(Number(params.get('days')) as (typeof REVIEW_DAYS)[number]) ? Number(params.get('days')) : REVIEW_DAYS[0];
  const open = (id: string | null) => setParams(withParams(params, { iv: id ?? '', page: params.get('page') ?? '' }), { replace: false });

  const error = rangeError(params);
  const apiQuery = tableQuery(params);
  const all = useQuery({
    queryKey: ['live', 'admin', 'interviews', apiQuery.toString()],
    queryFn: () => api<Paged<InterviewCard>>('GET', `/api/admin/interviews?${apiQuery}`),
    enabled: tab === 'all' && !error,
    placeholderData: (p) => p,
  });
  const reviewQuery = new URLSearchParams({ days: String(days), page: String(page), size: String(PAGE_SIZE) });
  const review = useQuery({
    queryKey: ['live', 'admin', 'review', reviewQuery.toString()],
    queryFn: () => api<Paged<ReviewItem>>('GET', `/api/admin/interviews/needs-review?${reviewQuery}`),
    enabled: tab === 'review',
    placeholderData: (p) => p,
  });

  return (
    <Stack spacing={3}>
      <Typography variant="h5" component="h1">Dashboard</Typography>
      <KpiTiles timeZone={timeZone} />

      <Tabs value={tab} aria-label="Interview views" onChange={(_: SyntheticEvent, v: 'all' | 'review') => change({ tab: v === 'review' ? 'review' : '' })}>
        <Tab value="all" label="All interviews" id="tab-all" aria-controls="panel-all" sx={{ minHeight: 48 }} />
        <Tab value="review" label="Needs review" id="tab-review" aria-controls="panel-review" sx={{ minHeight: 48 }} />
      </Tabs>

      {tab === 'all' && (
        <Stack spacing={2} role="tabpanel" id="panel-all" aria-labelledby="tab-all">
          <FilterBar params={params} onChange={change} onClear={() => setParams(new URLSearchParams(), { replace: true })} />
          {all.isError && <ErrorNote error={all.error} onRetry={() => void all.refetch()} />}
          {all.isPending && !error && <Box role="status" sx={{ display: 'flex', justifyContent: 'center', p: 4 }}><CircularProgress aria-label="Loading interviews" /></Box>}
          {all.data && all.data.items.length === 0 && <Alert severity="info">No interviews match these filters.</Alert>}
          {all.data && all.data.items.length > 0 && (
            <>
              <InterviewRowsTable label="Interviews" rows={all.data.items.map((card) => ({ card }))} timeZone={timeZone} onOpen={open} sort={sort}
                onSort={(f: SortField) => { const s = nextSort(sort, f); change({ sort: s.field === DEFAULT_SORT.field && s.dir === DEFAULT_SORT.dir ? '' : `${s.field},${s.dir}` }); }} />
              <PagingBar page={page} size={all.data.size} total={all.data.total} onPage={(p) => change({ page: p ? String(p) : '' })} />
            </>
          )}
        </Stack>
      )}

      {tab === 'review' && (
        <Stack spacing={2} role="tabpanel" id="panel-review" aria-labelledby="tab-review">
          <Typography color="text.secondary">
            Interviews that were closed automatically or by an Admin, exits entered with an earlier time, alerts nobody answered, and emails that failed and were not sent again.
          </Typography>
          <TextField label="Checked in during the last" select value={days} onChange={(e) => change({ days: e.target.value === String(REVIEW_DAYS[0]) ? '' : e.target.value })} sx={{ maxWidth: 240 }}>
            {REVIEW_DAYS.map((d) => <MenuItem key={d} value={d}>{d} days</MenuItem>)}
          </TextField>
          {review.isError && <ErrorNote error={review.error} onRetry={() => void review.refetch()} />}
          {review.isPending && <Box role="status" sx={{ display: 'flex', justifyContent: 'center', p: 4 }}><CircularProgress aria-label="Loading items" /></Box>}
          {review.data && review.data.items.length === 0 && <Alert severity="success">Nothing needs review in the last {days} days.</Alert>}
          {review.data && review.data.items.length > 0 && (
            <>
              <InterviewRowsTable label="Needs review" rows={review.data.items} timeZone={timeZone} onOpen={open} />
              <PagingBar page={page} size={review.data.size} total={review.data.total} onPage={(p) => change({ page: p ? String(p) : '' })} />
            </>
          )}
        </Stack>
      )}

      <InterviewDrawer id={openId} timeZone={timeZone} onClose={() => open(null)} />
    </Stack>
  );
}
