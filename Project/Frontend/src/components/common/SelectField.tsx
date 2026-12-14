// Reusable labelled select (FE-M01), same headless wiring as TextField.
import type { ReactNode } from 'react';
import { useTextField, type UseTextFieldOptions } from '../headless/useTextField';

export interface SelectOption {
  value: string;
  label: string;
}

export interface SelectFieldProps extends UseTextFieldOptions {
  label: ReactNode;
  options: readonly SelectOption[];
  placeholder?: string;
  className?: string;
}

export function SelectField({ label, options, placeholder, className, ...opts }: SelectFieldProps) {
  const f = useTextField(opts);
  const { readOnly, ...selectProps } = f.inputProps;
  return (
    <div className={['ui-field', f.hasError && 'ui-field--error', className].filter(Boolean).join(' ')}>
      <label className="ui-field__label" {...f.labelProps}>
        {label}
      </label>
      <select
        className="ui-field__input ui-field__select"
        {...selectProps}
        disabled={selectProps.disabled || readOnly}
      >
        {placeholder && (
          <option value="" disabled>
            {placeholder}
          </option>
        )}
        {options.map((o) => (
          <option key={o.value} value={o.value}>
            {o.label}
          </option>
        ))}
      </select>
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
