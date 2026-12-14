import type { InterviewCard } from '../../types';
import { guardCounters, visibleGuardCards } from './guardCards';

const mk = (id: string, status: InterviewCard['status'], deadlineAt: string): InterviewCard => ({ id, status, deadlineAt } as InterviewCard);

describe('visibleGuardCards', () => {
  it('orders Terminated, Overtime, Extended, then the rest by least time remaining', () => {
    const list = [
      mk('late-ok', 'IN_INTERVIEW', '2026-01-01T12:00:00Z'),
      mk('ext', 'EXTENDED', '2026-01-01T10:30:00Z'),
      mk('soon-ok', 'CHECKED_IN', '2026-01-01T10:20:00Z'),
      mk('over-b', 'OVERTIME', '2026-01-01T10:10:00Z'),
      mk('term', 'TERMINATED', '2026-01-01T11:00:00Z'),
      mk('over-a', 'OVERTIME', '2026-01-01T10:05:00Z'),
    ];
    expect(visibleGuardCards(list).map((c) => c.id)).toEqual(['term', 'over-a', 'over-b', 'ext', 'soon-ok', 'late-ok']);
  });

  it('hides EXITED cards and does not mutate its input', () => {
    const list = [mk('a', 'EXITED', '2026-01-01T10:00:00Z'), mk('b', 'IN_INTERVIEW', '2026-01-01T10:00:00Z')];
    const copy = [...list];
    expect(visibleGuardCards(list).map((c) => c.id)).toEqual(['b']);
    expect(list).toEqual(copy);
  });

  it('counts inside / overtime / terminated', () => {
    const v = visibleGuardCards([mk('a', 'OVERTIME', '2026-01-01T10:00:00Z'), mk('b', 'TERMINATED', '2026-01-01T10:00:00Z'), mk('c', 'EXTENDED', '2026-01-01T10:00:00Z'), mk('d', 'EXITED', '2026-01-01T10:00:00Z')]);
    expect(guardCounters(v)).toEqual({ inside: 3, overtime: 1, terminated: 1 });
  });
});
