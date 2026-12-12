// Headless text/select field (FE-U01 common element #1).
// Owns ids and ARIA wiring only. Rendering is up to the caller.

import { useId } from 'react';

export function useTextField(opts) {
  const id = useId();
  const inputId = `${id}-input`;
  const descriptionId = opts.description ? `${id}-desc` : undefined;
  const errorId = opts.error ? `${id}-err` : undefined;
  const describedBy = [descriptionId, errorId].filter(Boolean).join(' ') || undefined;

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
      onChange: (e) => opts.onChange?.(e.target.value),
    },
    descriptionProps: { id: descriptionId },
    errorProps: { id: errorId, role: 'alert' },
  };
}
