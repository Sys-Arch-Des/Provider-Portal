// Style E toggle (Figma "Style E/Toggle" 4:113): a 42x24 on/off switch, Main when on, Field when off.
// A real button with role="switch", so it works with the keyboard and announces its state. The caller names it,
// usually with aria-labelledby pointing at the visible text next to it. Busy or disabled uses aria-disabled, not the
// disabled attribute, so keyboard focus stays on the switch while its change is saved.
import type { ButtonHTMLAttributes } from 'react';

export interface SwitchProps extends Omit<ButtonHTMLAttributes<HTMLButtonElement>, 'onChange' | 'role'> {
  checked: boolean;
  onChange: (checked: boolean) => void;
  busy?: boolean;
}

export function Switch({ checked, onChange, busy, disabled, className, ...rest }: SwitchProps) {
  const inactive = Boolean(disabled || busy);
  return (
    <button
      {...rest}
      type="button"
      role="switch"
      aria-checked={checked}
      aria-busy={busy || undefined}
      aria-disabled={inactive || undefined}
      className={['ui-switch', className].filter(Boolean).join(' ')}
      onClick={() => {
        if (!inactive) onChange(!checked);
      }}
    />
  );
}
