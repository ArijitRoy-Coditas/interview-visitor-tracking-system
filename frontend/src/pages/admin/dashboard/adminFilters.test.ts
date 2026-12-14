import { dateTime, initials, todayIn } from '../../../format';
import { DEFAULT_SORT, filterQuery, nextSort, rangeError, readPage, readSort, readStatuses, tableQuery, withParams } from './adminFilters';

const p = (s: string) => new URLSearchParams(s);

describe('adminFilters', () => {
  it('reads the sort from the URL, falling back to newest check-in first for anything unknown', () => {
    expect(readSort(p(''))).toEqual(DEFAULT_SORT);
    expect(readSort(p('sort=candidate,asc'))).toEqual({ field: 'candidate', dir: 'asc' });
    expect(readSort(p('sort=room,desc'))).toEqual({ field: 'room', dir: 'desc' });
    expect(readSort(p('sort=room'))).toEqual({ field: 'room', dir: 'desc' });
    expect(readSort(p('sort=password,asc'))).toEqual(DEFAULT_SORT); // not a column: never forwarded to the server
    expect(readSort(p('sort=candidate;DROP,asc'))).toEqual(DEFAULT_SORT);
  });

  it('a header click flips the active column, a new column starts ascending, the date column starts newest first', () => {
    expect(nextSort({ field: 'candidate', dir: 'asc' }, 'candidate')).toEqual({ field: 'candidate', dir: 'desc' });
    expect(nextSort({ field: 'candidate', dir: 'desc' }, 'candidate')).toEqual({ field: 'candidate', dir: 'asc' });
    expect(nextSort(DEFAULT_SORT, 'room')).toEqual({ field: 'room', dir: 'asc' });
    expect(nextSort({ field: 'room', dir: 'asc' }, 'checkedInAt')).toEqual({ field: 'checkedInAt', dir: 'desc' });
  });

  it('builds the API query from the URL: trimmed filters only, sort, page, size', () => {
    expect(tableQuery(p('')).toString()).toBe('sort=checkedInAt%2Cdesc&page=0&size=25');
    const q = tableQuery(p('from=2026-05-01&to=2026-05-31&interviewerId=u1&roomId=r1&status=OVERTIME,TERMINATED&q=%20asha%20&sort=room,asc&page=2&tab=review&iv=abc&junk=1'));
    expect(Object.fromEntries(q)).toEqual({
      from: '2026-05-01', to: '2026-05-31', interviewerId: 'u1', roomId: 'r1', status: 'OVERTIME,TERMINATED', q: 'asha', sort: 'room,asc', page: '2', size: '25',
    });
  });

  it('filterQuery drops blanks and keys that are not filters', () => {
    expect(filterQuery(p('q=%20%20&from=&status=EXITED&page=3&iv=x')).toString()).toBe('status=EXITED');
  });

  it('page and status lists are read defensively', () => {
    expect(readPage(p('page=-3'))).toBe(0);
    expect(readPage(p('page=abc'))).toBe(0);
    expect(readPage(p('page=2.7'))).toBe(2);
    expect(readPage(p('page=4'))).toBe(4);
    expect(readStatuses(p('status=OVERTIME, TERMINATED,,'))).toEqual(['OVERTIME', 'TERMINATED']);
    expect(readStatuses(p(''))).toEqual([]);
  });

  it('flags a from date after the to date', () => {
    expect(rangeError(p('from=2026-06-01&to=2026-05-01'))).toMatch(/must not be after/);
    expect(rangeError(p('from=2026-05-01&to=2026-05-01'))).toBe('');
    expect(rangeError(p('from=2026-05-01'))).toBe('');
  });

  it('withParams sets and removes values and returns to page 1 unless the page itself changes', () => {
    expect(withParams(p('q=a&page=3&sort=room,asc'), { status: 'EXITED' }).toString()).toBe('q=a&sort=room%2Casc&status=EXITED');
    expect(withParams(p('q=a&page=3'), { q: '' }).toString()).toBe('');
    expect(withParams(p('q=a&page=3'), { page: '4' }).toString()).toBe('q=a&page=4');
    expect(withParams(p('q=a&page=3'), { page: '' }).toString()).toBe('q=a');
  });
});

describe('format helpers used by the Admin dashboard', () => {
  it('writes dates on a 24-hour clock in the company time zone', () => {
    expect(dateTime('2026-12-14T10:00:00Z', 'Asia/Kolkata')).toBe('14 Dec 15:30');
    expect(dateTime('2026-12-14T21:05:09Z', 'UTC', { seconds: true, year: true })).toBe('14 Dec 2026 21:05:09');
    expect(dateTime('2026-12-14T00:00:00Z', 'UTC')).toBe('14 Dec 00:00'); // midnight is 00, not 24
    expect(dateTime('2026-12-14T10:00:00Z', 'Not/AZone')).toMatch(/^\d\d Dec \d\d:\d\d$/); // unknown zone: no crash
    expect(dateTime(null)).toBe('');
  });

  it("today's date follows the company zone, not the browser's", () => {
    const instant = new Date('2026-12-14T20:00:00Z');
    expect(todayIn('UTC', instant)).toBe('2026-12-14');
    expect(todayIn('Asia/Kolkata', instant)).toBe('2026-12-15'); // already tomorrow there
    expect(todayIn('America/Los_Angeles', instant)).toBe('2026-12-14');
  });

  it('initials use the first two words', () => {
    expect(initials('Asha Verma')).toBe('AV');
    expect(initials('  neha   rao kumar ')).toBe('NR');
    expect(initials('Madonna')).toBe('M');
    expect(initials('')).toBe('');
  });
});
