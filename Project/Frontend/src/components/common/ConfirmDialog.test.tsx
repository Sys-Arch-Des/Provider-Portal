import { describe, expect, it } from 'vitest';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { useConfirmDialog, type ConfirmOptions } from '../headless/useConfirmDialog';
import { ConfirmDialog } from './ConfirmDialog';

function Harness({ options }: { options: ConfirmOptions }) {
  const dialog = useConfirmDialog();
  return (
    <>
      <button type="button" onClick={() => void dialog.confirm(options)}>
        Open
      </button>
      <ConfirmDialog dialog={dialog} />
    </>
  );
}

async function open(options: ConfirmOptions) {
  const user = userEvent.setup();
  render(<Harness options={options} />);
  await user.click(screen.getByRole('button', { name: 'Open' }));
  return user;
}

describe('ConfirmDialog', () => {
  it('renders nothing while closed', () => {
    render(<Harness options={{ title: 'End this promotion?' }} />);
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(document.querySelector('.ui-dialog-backdrop')).toBeNull();
  });

  it('renders into document.body with the default labels', async () => {
    await open({ title: 'Save changes?', message: 'Guests see them at once.' });
    const dialog = screen.getByRole('dialog', { name: 'Save changes?' });
    expect(dialog.closest('.ui-dialog-backdrop')?.parentElement).toBe(document.body);
    expect(screen.getByText('Guests see them at once.').className).toBe('ui-dialog__text');
    expect(screen.getByRole('button', { name: 'Cancel' })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Confirm' }).classList.contains('ui-btn--primary')).toBe(true);
  });

  it('uses an alertdialog and a danger button for the danger tone', async () => {
    await open({ title: 'End this promotion?', tone: 'danger', confirmLabel: 'End promotion', cancelLabel: 'Keep it' });
    const dialog = screen.getByRole('alertdialog', { name: 'End this promotion?' });
    expect(dialog.classList.contains('ui-dialog--danger')).toBe(true);
    expect(screen.getByRole('button', { name: 'End promotion' }).classList.contains('ui-btn--danger')).toBe(true);
    expect(screen.getByRole('button', { name: 'Keep it' })).toBeTruthy();
  });

  it('labels the reason box and marks it optional', async () => {
    await open({ title: 'Archive room?', reason: { label: 'Note', placeholder: 'Why?' } });
    const reason = screen.getByRole('textbox', { name: 'Note (optional)' });
    expect(reason.tagName).toBe('TEXTAREA');
    expect(reason.getAttribute('placeholder')).toBe('Why?');
  });

  it('closes with Escape', async () => {
    const user = await open({ title: 'End this promotion?' });
    await user.keyboard('{Escape}');
    expect(screen.queryByRole('dialog')).toBeNull();
  });
});
