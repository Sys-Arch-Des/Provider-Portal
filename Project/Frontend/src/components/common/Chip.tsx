// Reusable chip (FE-M01) for one on/off option, such as a room facility ("Free WiFi", "Kitchen").
// With `to` it is a link; otherwise it is a toggle button. For "pick exactly one", use ChoiceChips.
import type { ReactNode } from 'react';
import { Link } from 'react-router';

interface ChipBaseProps {
  children: ReactNode;
  selected?: boolean;
  className?: string;
}

export type ChipProps = ChipBaseProps &
  ({ to: string; onToggle?: never; disabled?: never } | { to?: never; onToggle: (selected: boolean) => void; disabled?: boolean });

export function Chip({ children, selected = false, className, to, onToggle, disabled }: ChipProps) {
  const classes = ['ui-chip', 'ui-chip--option', selected && 'ui-chip--on', className].filter(Boolean).join(' ');
  if (to !== undefined) {
    return (
      <Link className={classes} to={to}>
        {children}
        {/* A link has no pressed state, so say it in words. */}
        <span className="ui-visually-hidden">{selected ? ' (on)' : ' (off)'}</span>
      </Link>
    );
  }
  return (
    <button type="button" className={classes} aria-pressed={selected} disabled={disabled} onClick={() => onToggle(!selected)}>
      {children}
    </button>
  );
}
