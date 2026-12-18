import type { ReactNode } from 'react';
import { describe, expect, it } from 'vitest';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { useConfirmDialog, type ConfirmOptions } from '../headless/useConfirmDialog';
import { ConfirmDialog } from './ConfirmDialog';

function Harness({ options, extra }: { options: ConfirmOptions; extra?: ReactNode }) {
  const dialog = useConfirmDialog();
  return (
    <>
      <button type="button" onClick={() => void dialog.confirm(options)}>
        Open
      </button>
      <ConfirmDialog dialog={dialog}>{extra}</ConfirmDialog>
    </>
  );
}

async function open(options: ConfirmOptions, extra?: ReactNode) {
  const user = userEvent.setup();
  render(<Harness options={options} extra={extra} />);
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
    expect(screen.getByRole('alertdialog', { name: 'End this promotion?' })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'End promotion' }).classList.contains('ui-btn--danger')).toBe(true);
    expect(screen.getByRole('button', { name: 'Keep it' })).toBeTruthy();
  });

  it('labels a required reason box as in Figma and links its hint', async () => {
    await open({
      title: 'Cancel this stay?',
      reason: { label: 'Message to the guest', required: true, hint: 'Nam sees this in his cancellation email.' },
    });
    const reason = screen.getByRole('textbox', { name: 'Message to the guest (required)' });
    expect(reason.tagName).toBe('TEXTAREA');
    expect(screen.getByText('(required)').className).toBe('ui-dialog__required');
    expect(reason.getAttribute('aria-describedby')).toBe(screen.getByText('Nam sees this in his cancellation email.').id);
  });

  it('labels an optional reason box without a marker', async () => {
    await open({ title: 'Archive room?', reason: { label: 'Note', placeholder: 'Why?' } });
    const reason = screen.getByRole('textbox', { name: 'Note' });
    expect(reason.getAttribute('placeholder')).toBe('Why?');
    expect(reason.getAttribute('aria-describedby')).toBeNull();
  });

  it('renders extra content between the text and the buttons', async () => {
    await open({ title: 'End this promotion?', message: 'Text first.' }, <fieldset aria-label="When">chips</fieldset>);
    const dialog = screen.getByRole('dialog');
    const when = screen.getByRole('group', { name: 'When' });
    expect(dialog.contains(when)).toBe(true);
    expect(screen.getByText('Text first.').compareDocumentPosition(when) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
  });

  it('closes with Escape', async () => {
    const user = await open({ title: 'End this promotion?' });
    await user.keyboard('{Escape}');
    expect(screen.queryByRole('dialog')).toBeNull();
  });
});
