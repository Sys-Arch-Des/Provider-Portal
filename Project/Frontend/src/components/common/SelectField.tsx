// Reusable labelled select (FE-M01): Select plus label, hint and error, with the same headless wiring as TextField.
import type { ReactNode } from 'react';
import type { UseTextFieldOptions } from '../headless/useTextField';
import { Field } from './Field';
import { Select, type SelectOption } from './Select';

export interface SelectFieldProps extends UseTextFieldOptions {
  label: ReactNode;
  options: readonly SelectOption[];
  placeholder?: string;
  className?: string;
}

export function SelectField({ label, options, placeholder, className, ...opts }: SelectFieldProps) {
  return (
    <Field label={label} className={className} {...opts}>
      {({ readOnly, ...selectProps }) => (
        <Select
          {...selectProps}
          value={opts.value ?? ''}
          onChange={(v) => opts.onChange?.(v)}
          options={options}
          placeholder={placeholder}
          disabled={selectProps.disabled || readOnly}
        />
      )}
    </Field>
  );
}
