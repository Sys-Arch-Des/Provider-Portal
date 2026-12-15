// Reusable labelled text input (FE-M01) on top of the headless useTextField.
// className / inputClassName let a page restyle it (FE-U01).
import type { HTMLInputTypeAttribute, InputHTMLAttributes, ReactNode } from 'react';
import { useTextField, type UseTextFieldOptions } from '../headless/useTextField';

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
  const f = useTextField(opts);
  return (
    <div className={['ui-field', f.hasError && 'ui-field--error', className].filter(Boolean).join(' ')}>
      <label className="ui-field__label" {...f.labelProps}>
        {label}
      </label>
      <input
        className={['ui-field__input', inputClassName].filter(Boolean).join(' ')}
        type={type}
        autoComplete={autoComplete}
        inputMode={inputMode}
        placeholder={placeholder}
        {...f.inputProps}
      />
      {opts.description && (
        <p className="ui-field__hint" {...f.descriptionProps}>
          {opts.description}
        </p>
      )}
      {opts.error && (
        <p className="ui-field__error" {...f.errorProps}>
          {opts.error}
        </p>
      )}
    </div>
  );
}
