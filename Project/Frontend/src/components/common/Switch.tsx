// Style E toggle (Figma "Style E/Toggle" 4:113): a 42x24 on/off switch, Main when on, Field when off.
// A real button with role="switch", so it works with the keyboard and announces its state. The caller names it,
// usually with aria-labelledby pointing at the visible text next to it.
import type { ButtonHTMLAttributes } from 'react';

export interface SwitchProps extends Omit<ButtonHTMLAttributes<HTMLButtonElement>, 'onChange' | 'role'> {
  checked: boolean;
  onChange: (checked: boolean) => void;
  busy?: boolean;
}

export function Switch({ checked, onChange, busy, disabled, className, ...rest }: SwitchProps) {
  return (
    <button
      {...rest}
      type="button"
      role="switch"
      aria-checked={checked}
      aria-busy={busy || undefined}
      disabled={disabled || busy}
      className={['ui-switch', className].filter(Boolean).join(' ')}
      onClick={() => onChange(!checked)}
    />
  );
}
