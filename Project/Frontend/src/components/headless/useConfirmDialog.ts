// Headless confirm dialog (FE-U01): open and close, focus trap, an optional reason field and a returned promise.
// Ships no markup; components/common/ConfirmDialog renders it, or a page can render its own markup with the getters.
//
//   const dialog = useConfirmDialog();
//   const result = await dialog.confirm({ title: 'End this promotion?', tone: 'danger', confirmLabel: 'End promotion' });
//   if (result.confirmed) { ... }
//   <ConfirmDialog dialog={dialog} />
//
// Focus: on open it moves to the reason field if there is one, otherwise to Cancel (the safe choice).
// Tab and Shift+Tab stay inside the dialog; Escape, Cancel and a click on the backdrop resolve { confirmed: false }.
// On close, focus goes back to the element that had it before the dialog opened.

import { useCallback, useEffect, useId, useRef, useState, type ChangeEvent, type KeyboardEvent, type MouseEvent } from 'react';

export type ConfirmTone = 'default' | 'danger';

export interface ConfirmReasonOptions {
  label: string;
  /** Confirm stays disabled until the reason has some text. */
  required?: boolean;
  placeholder?: string;
  maxLength?: number;
  /** One line under the box, e.g. who reads it ("Nam sees this in his cancellation email."). */
  hint?: string;
}

export interface ConfirmOptions {
  title: string;
  message?: string;
  confirmLabel?: string;
  cancelLabel?: string;
  /** `danger` renders an alertdialog with a danger confirm button (cancel a booking, end a promotion). */
  tone?: ConfirmTone;
  /** Adds a text box; its trimmed text comes back as `reason`. */
  reason?: ConfirmReasonOptions;
}

export type ConfirmResult = { confirmed: true; reason?: string } | { confirmed: false };

const FOCUSABLE =
  'a[href], button:not([disabled]), textarea:not([disabled]), input:not([disabled]), select:not([disabled]), [tabindex]:not([tabindex="-1"])';

export function useConfirmDialog() {
  const id = useId();
  const titleId = `${id}-title`;
  const messageId = `${id}-message`;
  const reasonId = `${id}-reason`;
  const hintId = `${id}-hint`;

  const [options, setOptions] = useState<ConfirmOptions | null>(null);
  const [reason, setReason] = useState('');
  const resolver = useRef<((result: ConfirmResult) => void) | null>(null);
  const returnFocus = useRef<HTMLElement | null>(null);
  const dialogRef = useRef<HTMLDivElement | null>(null);

  const settle = useCallback((result: ConfirmResult) => {
    const resolve = resolver.current;
    resolver.current = null;
    setOptions(null);
    setReason('');
    resolve?.(result);
  }, []);

  /** Opens the dialog. A second call while it is open cancels the first one. */
  const confirm = useCallback((next: ConfirmOptions) => {
    if (resolver.current) {
      resolver.current({ confirmed: false });
    } else {
      returnFocus.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
    }
    setReason('');
    setOptions(next);
    return new Promise<ConfirmResult>((resolve) => {
      resolver.current = resolve;
    });
  }, []);

  const cancel = useCallback(() => settle({ confirmed: false }), [settle]);

  const trimmed = reason.trim();
  const canConfirm = Boolean(options) && (!options?.reason?.required || trimmed.length > 0);

  const accept = () => {
    if (!options || !canConfirm) return;
    settle({ confirmed: true, reason: options.reason && trimmed ? trimmed : undefined });
  };

  const isOpen = options !== null;

  // Move focus in on open; give it back on close.
  useEffect(() => {
    if (isOpen) {
      const dialog = dialogRef.current;
      (dialog?.querySelector<HTMLElement>('[data-initial-focus]') ?? dialog)?.focus();
      return;
    }
    const target = returnFocus.current;
    returnFocus.current = null;
    if (target?.isConnected) target.focus();
  }, [isOpen]);

  // A dialog that unmounts while open still answers its caller.
  useEffect(() => {
    const pending = resolver;
    return () => {
      pending.current?.({ confirmed: false });
      pending.current = null;
    };
  }, []);

  const onKeyDown = (e: KeyboardEvent<HTMLElement>) => {
    if (e.key === 'Escape') {
      e.preventDefault();
      cancel();
      return;
    }
    if (e.key !== 'Tab') return;
    const dialog = dialogRef.current;
    const items = dialog ? Array.from(dialog.querySelectorAll<HTMLElement>(FOCUSABLE)) : [];
    if (items.length === 0) {
      e.preventDefault();
      return;
    }
    const first = items[0];
    const last = items[items.length - 1];
    const active = document.activeElement;
    const inside = Boolean(dialog?.contains(active));
    if (e.shiftKey && (active === first || !inside)) {
      e.preventDefault();
      last.focus();
    } else if (!e.shiftKey && (active === last || !inside)) {
      e.preventDefault();
      first.focus();
    }
  };

  return {
    isOpen,
    options,
    reason,
    canConfirm,
    confirm,
    cancel,
    getBackdropProps: () => ({
      // Only a click on the backdrop itself, not one that started inside the dialog.
      onClick: (e: MouseEvent<HTMLElement>) => {
        if (e.target === e.currentTarget) cancel();
      },
    }),
    getDialogProps: () => ({
      ref: dialogRef,
      role: options?.tone === 'danger' ? ('alertdialog' as const) : ('dialog' as const),
      'aria-modal': true,
      'aria-labelledby': titleId,
      'aria-describedby': options?.message ? messageId : undefined,
      tabIndex: -1,
      onKeyDown,
    }),
    getTitleProps: () => ({ id: titleId }),
    getMessageProps: () => ({ id: messageId }),
    getReasonLabelProps: () => ({ htmlFor: reasonId }),
    getReasonHintProps: () => ({ id: hintId }),
    getReasonProps: () => ({
      id: reasonId,
      value: reason,
      onChange: (e: ChangeEvent<HTMLTextAreaElement | HTMLInputElement>) => setReason(e.target.value),
      required: options?.reason?.required,
      'aria-required': options?.reason?.required || undefined,
      maxLength: options?.reason?.maxLength,
      placeholder: options?.reason?.placeholder,
      'aria-describedby': options?.reason?.hint ? hintId : undefined,
      'data-initial-focus': true,
    }),
    getCancelProps: () => ({
      type: 'button' as const,
      onClick: cancel,
      'data-initial-focus': options?.reason ? undefined : true,
    }),
    getConfirmProps: () => ({
      type: 'button' as const,
      onClick: accept,
      disabled: !canConfirm,
    }),
  };
}

export type ConfirmDialogController = ReturnType<typeof useConfirmDialog>;
