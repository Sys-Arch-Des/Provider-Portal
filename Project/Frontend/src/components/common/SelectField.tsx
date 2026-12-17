// Reusable labelled select (FE-M01): Select plus label, hint and error, with the same headless wiring as TextField.
import type { ReactNode } from 'react';
import { useTextField, type UseTextFieldOptions } from '../headless/useTextField';
import { Select, type SelectOption } from './Select';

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
      <Select
        {...selectProps}
        value={opts.value ?? ''}
        onChange={(v) => opts.onChange?.(v)}
        options={options}
        placeholder={placeholder}
        disabled={selectProps.disabled || readOnly}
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
