import { afterEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, within } from '@testing-library/react';
import { ToastProvider, useToast } from './Toast';
import type { ToastInput } from '../headless/useToastQueue';

function Trigger({ toast }: { toast: ToastInput }) {
  const { show } = useToast();
  return (
    <button type="button" onClick={() => show(toast)}>
      Show
    </button>
  );
}

function renderWith(toast: ToastInput, max?: number) {
  render(
    <ToastProvider max={max}>
      <Trigger toast={toast} />
    </ToastProvider>,
  );
  return () => fireEvent.click(screen.getByRole('button', { name: 'Show' }));
}

const region = () => screen.getByRole('region', { name: 'Notifications' });

afterEach(() => vi.useRealTimers());

describe('Toast', () => {
  it('shows the message in a polite live region', () => {
    const show = renderWith({ message: 'Promotion saved', tone: 'ok' });
    expect(region().getAttribute('aria-live')).toBe('polite');
    show();
    const toast = within(region()).getByText('Promotion saved').parentElement!;
    expect(toast.classList.contains('ui-toast--ok')).toBe(true);
    expect(toast.getAttribute('role')).toBeNull();
  });

  it('makes a danger toast an alert', () => {
    renderWith({ message: 'Could not end the promotion', tone: 'danger' })();
    expect(screen.getByRole('alert').textContent).toContain('Could not end the promotion');
  });

  it('closes by itself after its duration', () => {
    vi.useFakeTimers();
    renderWith({ message: 'Saved', durationMs: 3000 })();
    act(() => vi.advanceTimersByTime(2999));
    expect(screen.queryByText('Saved')).not.toBeNull();
    act(() => vi.advanceTimersByTime(1));
    expect(screen.queryByText('Saved')).toBeNull();
  });

  it('keeps a toast with duration 0 until its OK link is used', () => {
    vi.useFakeTimers();
    renderWith({ message: 'This booking just changed. Reloaded.', durationMs: 0 })();
    act(() => vi.advanceTimersByTime(60_000));
    fireEvent.click(screen.getByRole('button', { name: 'OK' }));
    expect(screen.queryByText('This booking just changed. Reloaded.')).toBeNull();
  });

  it('shows no button on a toast that closes by itself', () => {
    renderWith({ message: 'Promotion saved' })();
    expect(within(region()).queryByRole('button')).toBeNull();
  });

  it('runs the action and closes', () => {
    const undo = vi.fn();
    renderWith({ message: 'Room archived', action: { label: 'Undo', onClick: undo } })();
    fireEvent.click(screen.getByRole('button', { name: 'Undo' }));
    expect(undo).toHaveBeenCalledOnce();
    expect(screen.queryByText('Room archived')).toBeNull();
  });

  it('shows at most `max` toasts, newest kept', () => {
    let n = 0;
    function Many() {
      const { show } = useToast();
      return (
        <button type="button" onClick={() => show({ message: `Toast ${++n}` })}>
          Show
        </button>
      );
    }
    render(
      <ToastProvider max={2}>
        <Many />
      </ToastProvider>,
    );
    const button = screen.getByRole('button', { name: 'Show' });
    fireEvent.click(button);
    fireEvent.click(button);
    fireEvent.click(button);
    const texts = within(region()).getAllByText(/^Toast/).map((el) => el.textContent);
    expect(texts).toEqual(['Toast 2', 'Toast 3']);
  });

  it('throws a clear error outside the provider', () => {
    const quiet = vi.spyOn(console, 'error').mockImplementation(() => {});
    expect(() => render(<Trigger toast={{ message: 'x' }} />)).toThrow('useToast must be used inside <ToastProvider>');
    quiet.mockRestore();
  });

  it('waits while the pointer is on it, then closes with the time that was left', () => {
    vi.useFakeTimers();
    renderWith({ message: 'Saved', durationMs: 3000 })();
    const toast = screen.getByText('Saved').parentElement!;
    act(() => vi.advanceTimersByTime(2000));
    fireEvent.mouseEnter(toast);
    act(() => vi.advanceTimersByTime(10_000));
    expect(screen.queryByText('Saved')).not.toBeNull();
    fireEvent.mouseLeave(toast);
    act(() => vi.advanceTimersByTime(999));
    expect(screen.queryByText('Saved')).not.toBeNull();
    act(() => vi.advanceTimersByTime(1));
    expect(screen.queryByText('Saved')).toBeNull();
  });

  it('waits while focus is on its action, so Undo can still be pressed', () => {
    vi.useFakeTimers();
    const onUndo = vi.fn();
    renderWith({ message: 'Promotion ended', durationMs: 3000, action: { label: 'Undo', onClick: onUndo } })();
    const undo = screen.getByRole('button', { name: 'Undo' });
    act(() => undo.focus());
    act(() => vi.advanceTimersByTime(10_000));
    fireEvent.click(undo);
    expect(onUndo).toHaveBeenCalledTimes(1);
    expect(screen.queryByText('Promotion ended')).toBeNull();
  });

  it('keeps waiting while the pointer is still on it after focus leaves', () => {
    vi.useFakeTimers();
    renderWith({ message: 'Promotion ended', durationMs: 3000, action: { label: 'Undo', onClick: () => {} } })();
    const toast = screen.getByText('Promotion ended').parentElement!;
    fireEvent.mouseEnter(toast);
    act(() => screen.getByRole('button', { name: 'Undo' }).focus());
    act(() => screen.getByRole('button', { name: 'Undo' }).blur());
    act(() => vi.advanceTimersByTime(10_000));
    expect(screen.queryByText('Promotion ended')).not.toBeNull();
    fireEvent.mouseLeave(toast);
    act(() => vi.advanceTimersByTime(3000));
    expect(screen.queryByText('Promotion ended')).toBeNull();
  });
});
