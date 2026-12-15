// Reusable chip group (FE-M01) on top of the headless useChoiceGroup.
// renderOption lets a page swap the chip look while keeping keyboard/ARIA behaviour.
import type { ReactNode } from 'react';
import { useChoiceGroup } from '../headless/useChoiceGroup';

export interface ChoiceOption<V extends string = string> {
  value: V;
  label: string;
}

export interface ChoiceChipsProps<V extends string> {
  label: string;
  options: readonly ChoiceOption<V>[];
  value: V | null | undefined;
  onChange: (value: V) => void;
  disabled?: boolean;
  className?: string;
  renderOption?: (option: ChoiceOption<V>, selected: boolean) => ReactNode;
}

export function ChoiceChips<V extends string>({
  label,
  options,
  value,
  onChange,
  disabled,
  className,
  renderOption,
}: ChoiceChipsProps<V>) {
  const group = useChoiceGroup({ options: options.map((o) => o.value), value, onChange, disabled });
  return (
    <fieldset className={['ui-chips', className].filter(Boolean).join(' ')}>
      <legend className="ui-field__label">{label}</legend>
      <div className="ui-chips__row" {...group.getGroupProps(label)}>
        {options.map((o) => {
          const selected = group.isSelected(o.value);
          return (
            <button
              key={o.value}
              className={['ui-chip', selected && 'ui-chip--selected'].filter(Boolean).join(' ')}
              {...group.getOptionProps(o.value)}
            >
              {renderOption ? renderOption(o, selected) : o.label}
            </button>
          );
        })}
      </div>
    </fieldset>
  );
}
