import { render, screen } from '@testing-library/react';
import Countdown, { countdownText, formatClock } from './Countdown';
import { resetServerClock, updateServerClock } from '../live/serverClock';

describe('countdown formatting', () => {
  it('formats minutes and hours', () => {
    expect(formatClock(75)).toBe('01:15');
    expect(formatClock(3725)).toBe('1:02:05');
    expect(formatClock(0)).toBe('00:00');
  });
  it('says left before the deadline and over after it', () => {
    expect(countdownText(300)).toBe('05:00 left');
    expect(countdownText(0)).toBe('00:00 left');
    expect(countdownText(-192)).toBe('+03:12 over');
    expect(countdownText(null)).toBe('');
  });
});

describe('<Countdown>', () => {
  afterEach(() => { resetServerClock(); vi.useRealTimers(); });

  it('uses the server clock, not the tablet clock', () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-01-01T10:00:00Z'));
    // the tablet is 10 minutes slow: the server says it is 10:10:00
    updateServerClock('2026-01-01T10:10:00Z');
    render(<Countdown deadlineAt="2026-01-01T10:15:00Z" />);
    expect(screen.getByRole('timer')).toHaveTextContent('05:00 left');
  });

  it('shows overtime as +mm:ss over', () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-01-01T10:20:00Z'));
    render(<Countdown deadlineAt="2026-01-01T10:15:00Z" />);
    expect(screen.getByRole('timer')).toHaveTextContent('+05:00 over');
  });
});
