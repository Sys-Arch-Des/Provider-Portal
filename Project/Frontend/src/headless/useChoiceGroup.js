// Headless single-choice group (FE-U01 common element #2), used for chips,
// segmented controls or radio cards. Implements the ARIA radiogroup pattern
// with roving tabindex and arrow-key navigation.

import { useRef } from 'react';

export function useChoiceGroup({ options, value, onChange, disabled }) {
  const refs = useRef(new Map());

  const focusAndSelect = (index) => {
    const next = options[(index + options.length) % options.length];
    onChange(next);
    refs.current.get(next)?.focus();
  };

  const onKeyDown = (e, index) => {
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
    isSelected: (option) => option === value,
    getGroupProps: (label) => ({
      role: 'radiogroup',
      'aria-label': label,
      'aria-disabled': disabled || undefined,
    }),
    getOptionProps: (option) => {
      const index = options.indexOf(option);
      return {
        ref: (el) => {
          if (el) refs.current.set(option, el);
          else refs.current.delete(option);
        },
        type: 'button',
        role: 'radio',
        'aria-checked': option === value,
        tabIndex: option === tabStop ? 0 : -1,
        disabled,
        onClick: () => !disabled && onChange(option),
        onKeyDown: (e) => onKeyDown(e, index),
      };
    },
  };
}
