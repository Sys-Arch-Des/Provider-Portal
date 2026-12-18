// Reusable chip (FE-M01) for one on/off option, such as a room facility ("Free Wi-Fi", "Kitchen").
// With `to` it is a link, with `onToggle` a toggle button, and with neither a read-only label.
// For "pick exactly one", use ChoiceChips.
import type { ReactNode } from 'react';
import { Link } from 'react-router';

interface ChipBaseProps {
  children: ReactNode;
  selected?: boolean;
  className?: string;
}

export type ChipProps = ChipBaseProps &
  (
    | { to: string; onToggle?: never; disabled?: never }
    | { to?: never; onToggle: (selected: boolean) => void; disabled?: boolean }
    | { to?: never; onToggle?: never; disabled?: never }
  );

export function Chip({ children, selected = false, className, to, onToggle, disabled }: ChipProps) {
  const classes = ['ui-chip', 'ui-chip--option', selected && 'ui-chip--on', className].filter(Boolean).join(' ');
  // A link or a label has no pressed state, so say it in words.
  const state = <span className="ui-visually-hidden">{selected ? ' (on)' : ' (off)'}</span>;
  if (to !== undefined) {
    return (
      <Link className={classes} to={to}>
        {children}
        {state}
      </Link>
    );
  }
  if (!onToggle) {
    return (
      <span className={`${classes} ui-chip--static`}>
        {children}
        {state}
      </span>
    );
  }
  return (
    <button type="button" className={classes} aria-pressed={selected} disabled={disabled} onClick={() => onToggle(!selected)}>
      {children}
    </button>
  );
}
