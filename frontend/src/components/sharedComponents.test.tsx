import { act, render, renderHook, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { vi } from 'vitest';
import ConfirmDialog from './ConfirmDialog';
import PagingBar from './PagingBar';
import { useDebounced } from './useDebounced';

describe('useDebounced', () => {
  it('only publishes the value after it stops changing', () => {
    vi.useFakeTimers();
    const { result, rerender } = renderHook(({ v }) => useDebounced(v, 300), { initialProps: { v: 'a' } });
    rerender({ v: 'ab' });
    rerender({ v: 'abc' });
    expect(result.current).toBe('a');
    act(() => { vi.advanceTimersByTime(299); });
    expect(result.current).toBe('a');
    act(() => { vi.advanceTimersByTime(2); });
    expect(result.current).toBe('abc');
    vi.useRealTimers();
  });
});

describe('PagingBar', () => {
  it('shows the range and disables Previous on the first page / Next on the last', async () => {
    const onPage = vi.fn();
    const { rerender } = render(<PagingBar page={0} size={25} total={60} onPage={onPage} />);
    expect(screen.getByText('1-25 of 60')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Previous' })).toBeDisabled();
    await userEvent.click(screen.getByRole('button', { name: 'Next' }));
    expect(onPage).toHaveBeenCalledWith(1);
    rerender(<PagingBar page={2} size={25} total={60} onPage={onPage} />);
    expect(screen.getByText('51-60 of 60')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Next' })).toBeDisabled();
  });
  it('handles an empty result', () => {
    render(<PagingBar page={0} size={25} total={0} onPage={() => {}} />);
    expect(screen.getByText('0-0 of 0')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Next' })).toBeDisabled();
  });
});

describe('ConfirmDialog', () => {
  it('confirms, cancels with Escape, and announces errors', async () => {
    const onConfirm = vi.fn(); const onClose = vi.fn();
    const { rerender } = render(<ConfirmDialog open title="Sure?" confirmLabel="Do it" onConfirm={onConfirm} onClose={onClose}>Body text</ConfirmDialog>);
    expect(screen.getByRole('dialog', { name: 'Sure?' })).toHaveAccessibleDescription('Body text');
    await userEvent.click(screen.getByRole('button', { name: 'Do it' }));
    expect(onConfirm).toHaveBeenCalledTimes(1);
    await userEvent.keyboard('{Escape}');
    expect(onClose).toHaveBeenCalled();
    rerender(<ConfirmDialog open title="Sure?" confirmLabel="Do it" error={new Error('Nope')} onConfirm={onConfirm} onClose={onClose}>Body text</ConfirmDialog>);
    expect(screen.getByRole('alert')).toHaveTextContent('Nope');
  });
});
