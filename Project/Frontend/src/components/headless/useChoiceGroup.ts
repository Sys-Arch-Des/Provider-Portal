// Headless single-choice group (FE-U01 common element #2), used for chips,
// segmented controls or radio cards. Implements the ARIA radiogroup pattern
// with roving tabindex and arrow-key navigation.

import { useRef, type KeyboardEvent } from 'react';

export interface UseChoiceGroupOptions<V> {
  options: readonly V[];
  value: V | null | undefined;
  onChange: (value: V) => void;
  disabled?: boolean;
}

export function useChoiceGroup<V>({ options, value, onChange, disabled }: UseChoiceGroupOptions<V>) {
  const refs = useRef(new Map<V, HTMLElement>());

  const focusAndSelect = (index: number) => {
    const next = options[(index + options.length) % options.length];
    onChange(next);
    refs.current.get(next)?.focus();
  };

  const onKeyDown = (e: KeyboardEvent<HTMLElement>, index: number) => {
    if (disabled) return;
    if (e.key === 'ArrowRight' || e.key === 'ArrowDown') {
      e.preventDefault();
      focusAndSelect(index + 1);
    } else if (e.key === 'ArrowLeft' || e.key === 'ArrowUp') {
      e.preventDefault();
      focusAndSelect(index - 1);
    }
  };

  const tabStop = value ?? options[0];

  return {
    isSelected: (option: V) => option === value,
    getGroupProps: (label: string) => ({
      role: 'radiogroup' as const,
      'aria-label': label,
      'aria-disabled': disabled || undefined,
    }),
    getOptionProps: (option: V) => {
      const index = options.indexOf(option);
      return {
        ref: (el: HTMLElement | null) => {
          if (el) refs.current.set(option, el);
          else refs.current.delete(option);
        },
        type: 'button' as const,
        role: 'radio' as const,
        'aria-checked': option === value,
        tabIndex: option === tabStop ? 0 : -1,
        disabled,
        onClick: () => !disabled && onChange(option),
        onKeyDown: (e: KeyboardEvent<HTMLElement>) => onKeyDown(e, index),
      };
    },
  };
}
