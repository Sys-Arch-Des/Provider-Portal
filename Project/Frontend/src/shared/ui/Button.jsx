// Reusable button (FE-M01). Presentation only; callers pass behaviour.

export function Button({ variant = 'secondary', busy, className, children, disabled, ...rest }) {
  return (
    <button
      type="button"
      {...rest}
      disabled={disabled || busy}
      aria-busy={busy || undefined}
      className={['ui-btn', `ui-btn--${variant}`, className].filter(Boolean).join(' ')}
    >
      {children}
    </button>
  );
}
