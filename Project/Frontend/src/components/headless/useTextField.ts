// Headless form field (FE-U01 common element #1).
// Owns ids and ARIA wiring only. Rendering is up to the caller.

import { useId, type ChangeEvent, type ReactNode } from 'react';

export interface UseTextFieldOptions {
  id?: string;
  value?: string;
  onChange?: (value: string) => void;
  description?: ReactNode;
  error?: ReactNode;
  /** Id of an element outside the field that also describes it, such as a password checklist. */
  describedBy?: string;
  readOnly?: boolean;
  disabled?: boolean;
  required?: boolean;
}

export function useTextField(opts: UseTextFieldOptions) {
  const id = useId();
  const fieldId = opts.id ?? id;
  const inputId = opts.id ?? `${id}-input`;
  const descriptionId = opts.description ? `${fieldId}-desc` : undefined;
  const errorId = opts.error ? `${fieldId}-err` : undefined;
  const describedBy = [opts.describedBy, descriptionId, errorId].filter(Boolean).join(' ') || undefined;

  return {
    hasError: Boolean(opts.error),
    labelProps: { htmlFor: inputId },
    inputProps: {
      id: inputId,
      value: opts.value,
      readOnly: opts.readOnly,
      disabled: opts.disabled,
      required: opts.required,
      'aria-invalid': opts.error ? true : undefined,
      'aria-describedby': describedBy,
      onChange: (e: ChangeEvent<HTMLInputElement | HTMLSelectElement | HTMLTextAreaElement>) =>
        opts.onChange?.(e.target.value),
    },
    descriptionProps: { id: descriptionId },
    errorProps: { id: errorId, role: 'alert' as const },
  };
}
