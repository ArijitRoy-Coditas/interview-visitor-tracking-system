import { addDays, dash, daysBetween, defaultRange, effectiveFilters, fmtMinutes, fmtPct, fmtSeconds, rangeProblem, reportQuery } from './reportFilters';
import { niceMax } from './charts';

describe('report filters', () => {
  it('does date arithmetic on plain dates across month, year and leap boundaries', () => {
    expect(addDays('2026-03-01', -1)).toBe('2026-02-28');
    expect(addDays('2024-03-01', -1)).toBe('2024-02-29');
    expect(addDays('2026-12-31', 1)).toBe('2027-01-01');
    expect(daysBetween('2026-03-10', '2026-03-10')).toBe(1);
    expect(daysBetween('2025-01-01', '2026-01-01')).toBe(366);
  });

  it('defaults to the last 30 days including today in the company zone', () => {
    // 23:30 UTC on 13 Dec is already 14 Dec in Kolkata
    const now = new Date('2026-12-13T23:30:00Z');
    expect(defaultRange('Asia/Kolkata', now)).toEqual({ from: '2026-11-15', to: '2026-12-14' });
    expect(defaultRange('UTC', now)).toEqual({ from: '2026-11-14', to: '2026-12-13' });
    expect(daysBetween(defaultRange('UTC', now).from, defaultRange('UTC', now).to)).toBe(30);
  });

  it('uses the URL values and fills only the missing dates', () => {
    const f = effectiveFilters(new URLSearchParams('from=2026-01-01&roomId=r1&status=EXITED&position=%20qa%20&junk=1'), 'UTC');
    expect(f.from).toBe('2026-01-01');
    expect(f.to).toMatch(/^\d{4}-\d{2}-\d{2}$/);
    expect(f).toMatchObject({ roomId: 'r1', status: 'EXITED', position: 'qa' });
    expect(f).not.toHaveProperty('junk');
    expect(reportQuery(f).get('roomId')).toBe('r1');
    expect(reportQuery({ from: '2026-01-01', to: '2026-01-02', roomId: '' }).has('roomId')).toBe(false);
  });

  it('applies the same range rules as the server', () => {
    expect(rangeProblem('2026-03-10', '2026-03-10')).toBe('');
    expect(rangeProblem('', '2026-03-10')).toMatch(/Choose/);
    expect(rangeProblem('2026-03-11', '2026-03-10')).toMatch(/must not be after/);
    expect(rangeProblem('2025-01-01', '2026-01-01')).toBe('');            // 366 days
    expect(rangeProblem('2025-01-01', '2026-01-02')).toMatch(/at most 366/); // 367 days
  });

  it('shows a dash for no data, never zero minutes', () => {
    expect(fmtMinutes(undefined)).toBe(dash);
    expect(fmtSeconds(undefined)).toBe(dash);
    expect(fmtPct(undefined)).toBe(dash);
    expect(fmtMinutes(2600)).toBe('43.3 min');
    expect(fmtMinutes(0)).toBe('0.0 min'); // a real zero is a number
    expect(fmtPct(40)).toBe('40.0%');
    expect(fmtSeconds(340)).toBe('5 min 40 s');
  });

  it('rounds chart axes to friendly numbers', () => {
    expect([0, 1, 3, 7, 23, 130, 4100].map(niceMax)).toEqual([1, 1, 3, 10, 25, 200, 5000]);
  });
});
