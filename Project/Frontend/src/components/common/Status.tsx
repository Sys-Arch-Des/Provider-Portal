// Style E status (Figma 2:122): a square dot plus a label. Generic; callers map their own states to a tone.
import type { ReactNode } from 'react';

export type StatusTone = 'new-request' | 'ok' | 'danger' | 'muted' | 'field';

export interface StatusProps {
  tone: StatusTone;
  children: ReactNode;
  className?: string;
}

export function Status({ tone, children, className }: StatusProps) {
  return (
    <span className={['ui-status', `ui-status--${tone}`, className].filter(Boolean).join(' ')}>
      <span className="ui-status__dot" aria-hidden="true" />
      {children}
    </span>
  );
}
