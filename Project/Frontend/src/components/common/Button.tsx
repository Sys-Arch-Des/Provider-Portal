// Reusable button (FE-M01). Presentation only; callers pass behaviour.
import type { ButtonHTMLAttributes } from 'react';

export type ButtonVariant = 'primary' | 'secondary' | 'danger' | 'link';

export interface ButtonProps extends ButtonHTMLAttributes<HTMLButtonElement> {
  variant?: ButtonVariant;
  busy?: boolean;
}

export function Button({
  type = 'button',
  variant = 'secondary',
  busy,
  className,
  children,
  disabled,
  ...rest
}: ButtonProps) {
  return (
    <button
      {...rest}
      type={type}
      disabled={disabled || busy}
      aria-busy={busy || undefined}
      className={['ui-btn', `ui-btn--${variant}`, className].filter(Boolean).join(' ')}
    >
      {children}
    </button>
  );
}
