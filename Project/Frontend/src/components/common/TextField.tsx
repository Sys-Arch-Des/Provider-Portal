// Reusable labelled text input (FE-M01) on top of Field.
// className / inputClassName let a page restyle it (FE-U01).
import type { HTMLInputTypeAttribute, InputHTMLAttributes, ReactNode } from 'react';
import type { UseTextFieldOptions } from '../headless/useTextField';
import { Field } from './Field';

export interface TextFieldProps extends UseTextFieldOptions {
  label: ReactNode;
  className?: string;
  inputClassName?: string;
  type?: HTMLInputTypeAttribute;
  autoComplete?: string;
  inputMode?: InputHTMLAttributes<HTMLInputElement>['inputMode'];
  /** Example text shown in the empty box; it disappears as soon as the user types. */
  placeholder?: string;
}

export function TextField({
  label,
  className,
  inputClassName,
  type = 'text',
  autoComplete,
  inputMode,
  placeholder,
  ...opts
}: TextFieldProps) {
  return (
    <Field label={label} className={className} {...opts}>
      {(controlProps) => (
        <input
          className={['ui-field__input', inputClassName].filter(Boolean).join(' ')}
          type={type}
          autoComplete={autoComplete}
          inputMode={inputMode}
          placeholder={placeholder}
          {...controlProps}
        />
      )}
    </Field>
  );
}
