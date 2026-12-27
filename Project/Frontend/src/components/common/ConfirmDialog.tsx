// Style E confirm dialog (FE-M01, Figma "Style E/Dialog" 4:72) on top of the headless useConfirmDialog. Presentation
// only: the hook owns open/close, focus and the promise. Rendered into document.body so it sits above the header and
// tab bar. Used for "End a promotion" (2.8), cancel booking (2.6) and archive room (2.4).
// `children` go between the text and the reason box, e.g. the "When" chips of 2.8 End a promotion.
import type { ReactNode } from 'react';
import { createPortal } from 'react-dom';
import type { ConfirmDialogController } from '../headless/useConfirmDialog';
import { Button } from './Button';

export interface ConfirmDialogProps {
  dialog: ConfirmDialogController;
  children?: ReactNode;
}

export function ConfirmDialog({ dialog, children }: ConfirmDialogProps) {
  const { options } = dialog;
  if (!options) return null;
  const danger = options.tone === 'danger';
  const reason = options.reason;

  return createPortal(
    <div className="ui-dialog-backdrop" {...dialog.getBackdropProps()}>
      <div className="ui-dialog" {...dialog.getDialogProps()}>
        <h2 className="ui-dialog__title" {...dialog.getTitleProps()}>
          {options.title}
        </h2>
        {options.message && (
          <p className="ui-dialog__text" {...dialog.getMessageProps()}>
            {options.message}
          </p>
        )}
        {children}
        {reason && (
          <div className="ui-field ui-dialog__field">
            <label className="ui-field__label" {...dialog.getReasonLabelProps()}>
              {reason.label}
              {reason.required && <span className="ui-dialog__required"> (required)</span>}
            </label>
            <textarea className="ui-field__input ui-dialog__reason" {...dialog.getReasonProps()} />
            {reason.hint && (
              <p className="ui-field__hint" {...dialog.getReasonHintProps()}>
                {reason.hint}
              </p>
            )}
          </div>
        )}
        <div className="ui-dialog__actions">
          <Button {...dialog.getCancelProps()}>{options.cancelLabel ?? 'Cancel'}</Button>
          <Button variant={danger ? 'danger' : 'primary'} {...dialog.getConfirmProps()}>
            {options.confirmLabel ?? 'Confirm'}
          </Button>
        </div>
      </div>
    </div>,
    document.body,
  );
}
