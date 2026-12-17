import { describe, expect, it, vi } from 'vitest';
import { act, render, renderHook, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { useConfirmDialog, type ConfirmOptions, type ConfirmResult } from './useConfirmDialog';

// Plain markup on purpose: the hook must work without components/common/ConfirmDialog.
function Demo({ options, onResult }: { options: ConfirmOptions; onResult: (result: ConfirmResult) => void }) {
  const dialog = useConfirmDialog();
  return (
    <div>
      <button type="button" onClick={async () => onResult(await dialog.confirm(options))}>
        Open
      </button>
      {dialog.options && (
        <div data-testid="backdrop" {...dialog.getBackdropProps()}>
          <div {...dialog.getDialogProps()}>
            <h2 {...dialog.getTitleProps()}>{dialog.options.title}</h2>
            {dialog.options.message && <p {...dialog.getMessageProps()}>{dialog.options.message}</p>}
            {dialog.options.reason && (
              <>
                <label {...dialog.getReasonLabelProps()}>{dialog.options.reason.label}</label>
                <textarea {...dialog.getReasonProps()} />
              </>
            )}
            <button {...dialog.getCancelProps()}>Cancel</button>
            <button {...dialog.getConfirmProps()}>OK</button>
          </div>
        </div>
      )}
    </div>
  );
}

const END: ConfirmOptions = { title: 'End this promotion?', message: 'Rooms lose the discount for new quotes.' };

async function openDemo(options: ConfirmOptions) {
  const user = userEvent.setup();
  const onResult = vi.fn();
  render(<Demo options={options} onResult={onResult} />);
  await user.click(screen.getByRole('button', { name: 'Open' }));
  return { user, onResult };
}

describe('useConfirmDialog', () => {
  it('links the title and message, focuses Cancel, and resolves confirmed', async () => {
    const { user, onResult } = await openDemo(END);
    const dialog = screen.getByRole('dialog', { name: 'End this promotion?' });
    expect(dialog.getAttribute('aria-modal')).toBe('true');
    expect(dialog.getAttribute('aria-describedby')).toBe(screen.getByText(END.message!).id);
    expect(document.activeElement).toBe(screen.getByRole('button', { name: 'Cancel' }));

    await user.click(screen.getByRole('button', { name: 'OK' }));
    expect(onResult).toHaveBeenCalledWith({ confirmed: true, reason: undefined });
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(document.activeElement).toBe(screen.getByRole('button', { name: 'Open' }));
  });

  it.each([
    ['Escape', async (user: ReturnType<typeof userEvent.setup>) => user.keyboard('{Escape}')],
    ['Cancel', async (user: ReturnType<typeof userEvent.setup>) => user.click(screen.getByRole('button', { name: 'Cancel' }))],
    ['a click on the backdrop', async (user: ReturnType<typeof userEvent.setup>) => user.click(screen.getByTestId('backdrop'))],
  ])('resolves not confirmed on %s', async (_, close) => {
    const { user, onResult } = await openDemo(END);
    await close(user);
    expect(onResult).toHaveBeenCalledWith({ confirmed: false });
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(document.activeElement).toBe(screen.getByRole('button', { name: 'Open' }));
  });

  it('ignores a click inside the dialog', async () => {
    const { user, onResult } = await openDemo(END);
    await user.click(screen.getByText('End this promotion?'));
    expect(onResult).not.toHaveBeenCalled();
    expect(screen.getByRole('dialog')).toBeTruthy();
  });

  it('keeps Tab and Shift+Tab inside the dialog', async () => {
    const { user } = await openDemo(END);
    const cancel = screen.getByRole('button', { name: 'Cancel' });
    const ok = screen.getByRole('button', { name: 'OK' });
    await user.tab();
    expect(document.activeElement).toBe(ok);
    await user.tab();
    expect(document.activeElement).toBe(cancel);
    await user.tab({ shift: true });
    expect(document.activeElement).toBe(ok);
  });

  it('renders an alertdialog for the danger tone', async () => {
    await openDemo({ ...END, tone: 'danger' });
    expect(screen.getByRole('alertdialog', { name: 'End this promotion?' })).toBeTruthy();
  });

  it('focuses a required reason, keeps OK disabled until it has text, and returns it trimmed', async () => {
    const { user, onResult } = await openDemo({ title: 'Cancel booking?', reason: { label: 'Reason', required: true } });
    const reason = screen.getByLabelText('Reason');
    const ok = screen.getByRole('button', { name: 'OK' }) as HTMLButtonElement;
    expect(document.activeElement).toBe(reason);
    expect(reason.getAttribute('aria-required')).toBe('true');
    expect(ok.disabled).toBe(true);

    await user.type(reason, '   ');
    expect(ok.disabled).toBe(true);
    await user.type(reason, 'Guest asked ');
    expect(ok.disabled).toBe(false);
    await user.click(ok);
    expect(onResult).toHaveBeenCalledWith({ confirmed: true, reason: 'Guest asked' });
  });

  it('returns no reason when an optional reason is left empty', async () => {
    const { user, onResult } = await openDemo({ title: 'Archive room?', reason: { label: 'Note' } });
    await user.click(screen.getByRole('button', { name: 'OK' }));
    expect(onResult).toHaveBeenCalledWith({ confirmed: true, reason: undefined });
  });

  it('a second confirm cancels the first one', async () => {
    const { result } = renderHook(() => useConfirmDialog());
    let first!: Promise<ConfirmResult>;
    act(() => {
      first = result.current.confirm({ title: 'A' });
    });
    act(() => {
      void result.current.confirm({ title: 'B' });
    });
    await expect(first).resolves.toEqual({ confirmed: false });
    expect(result.current.options?.title).toBe('B');
  });

  it('resolves not confirmed when it unmounts while open', async () => {
    const { result, unmount } = renderHook(() => useConfirmDialog());
    let pending!: Promise<ConfirmResult>;
    act(() => {
      pending = result.current.confirm({ title: 'A' });
    });
    unmount();
    await expect(pending).resolves.toEqual({ confirmed: false });
  });
});
