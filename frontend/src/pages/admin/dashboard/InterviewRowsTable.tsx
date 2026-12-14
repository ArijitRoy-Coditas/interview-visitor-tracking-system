import { Box, Link, Paper, Table, TableBody, TableCell, TableContainer, TableHead, TableRow, TableSortLabel, Typography } from '@mui/material';
import Countdown from '../../../components/Countdown';
import StatusChip from '../../../components/StatusChip';
import { dateTime } from '../../../format';
import type { InterviewCard } from '../../../types';
import type { Sort, SortField } from './adminFilters';
import FlagChips from './FlagChips';
import type { ReviewReason } from './adminTypes';

export interface Row { card: InterviewCard; reasons?: ReviewReason[] }

interface Props {
  rows: Row[];
  label: string;
  timeZone?: string;
  onOpen: (id: string) => void;
  /** Sortable headers (the interview table); the needs-review list has none. */
  sort?: Sort;
  onSort?: (field: SortField) => void;
}

const COLUMNS: { field?: SortField; label: string }[] = [
  { field: 'ref', label: 'Reference' }, { field: 'candidate', label: 'Candidate' }, { field: 'interviewer', label: 'Interviewer' },
  { field: 'room', label: 'Room' }, { field: 'status', label: 'Status' }, { field: 'checkedInAt', label: 'Checked in' }, { label: 'Time' },
];

/** Time column: the live countdown while the candidate is inside, the exit time afterwards. */
function TimeCell({ card, timeZone }: { card: InterviewCard; timeZone?: string }) {
  if (card.status === 'EXITED') return <>{card.exitedAt ? `Exited ${dateTime(card.exitedAt, timeZone)}` : 'Exited'}</>;
  if (card.status === 'TERMINATED') return <>Must leave</>;
  return <Countdown deadlineAt={card.deadlineAt} />;
}

export default function InterviewRowsTable({ rows, label, timeZone, onOpen, sort, onSort }: Props) {
  return (
    <TableContainer component={Paper} variant="outlined" sx={{ overflowX: 'auto' }}>
      <Table aria-label={label} size="small">
        <TableHead>
          <TableRow>
            {COLUMNS.map((c) => (
              <TableCell key={c.label} sortDirection={sort && c.field === sort.field ? sort.dir : false} sx={{ whiteSpace: 'nowrap' }}>
                {c.field && sort && onSort ? (
                  <TableSortLabel active={c.field === sort.field} direction={c.field === sort.field ? sort.dir : 'asc'} onClick={() => onSort(c.field!)} sx={{ minHeight: 44 }}>{c.label}</TableSortLabel>
                ) : c.label}
              </TableCell>
            ))}
          </TableRow>
        </TableHead>
        <TableBody>
          {rows.map(({ card, reasons }) => (
            <TableRow key={card.id} hover onClick={() => onOpen(card.id)} sx={{ cursor: 'pointer' }}>
              <TableCell sx={{ whiteSpace: 'nowrap' }}>{card.ref}</TableCell>
              <TableCell>
                <Link component="button" type="button" underline="hover" onClick={(e) => { e.stopPropagation(); onOpen(card.id); }}
                  aria-label={`Open details of ${card.candidateName}, ${card.ref}`} sx={{ textAlign: 'left', fontWeight: 600, minHeight: 44 }}>{card.candidateName}</Link>
                <Typography variant="body2" color="text.secondary">{card.position}</Typography>
              </TableCell>
              <TableCell>{card.interviewerName}</TableCell>
              <TableCell>{card.roomName}</TableCell>
              <TableCell><StatusChip status={card.status} /><FlagChips card={card} reasons={reasons} /></TableCell>
              <TableCell sx={{ whiteSpace: 'nowrap' }}>{dateTime(card.checkedInAt, timeZone)}</TableCell>
              <TableCell sx={{ whiteSpace: 'nowrap' }}><Box component="span"><TimeCell card={card} timeZone={timeZone} /></Box></TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
    </TableContainer>
  );
}
