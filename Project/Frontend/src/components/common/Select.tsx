// Reusable select control (FE-M01): the box and its arrow, without a label or error text.
// Give it an `aria-label`, or use SelectField when it needs a visible label, hint or error.
import type { SelectHTMLAttributes } from 'react';

export interface SelectOption<V extends string = string> {
  value: V;
  label: string;
}

export interface SelectProps<V extends string = string>
  extends Omit<SelectHTMLAttributes<HTMLSelectElement>, 'value' | 'onChange' | 'children' | 'multiple'> {
  options: readonly SelectOption<V>[];
  /** Empty string shows the placeholder. */
  value: V | '';
  onChange: (value: V) => void;
  placeholder?: string;
}

export function Select<V extends string>({ options, value, onChange, placeholder, className, ...rest }: SelectProps<V>) {
  return (
    <select
      {...rest}
      className={['ui-field__input', 'ui-field__select', className].filter(Boolean).join(' ')}
      value={value}
      onChange={(e) => onChange(e.target.value as V)}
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
  );
}
