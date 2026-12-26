// One box of the search card (Figma "Criterion · Dates", "Criterion · Guests"): a small label over the chosen value.
// Pressing it opens a panel with the inputs. Escape, Done or a click outside closes it.
import { useEffect, useId, useRef, useState, type ReactNode } from 'react';
import { Button } from '../../../components/common/Button';

export interface CriterionMenuProps {
  label: string;
  value: string;
  error?: string;
  className?: string;
  children: ReactNode;
}

export function CriterionMenu({ label, value, error, className, children }: CriterionMenuProps) {
  const id = useId();
  const [open, setOpen] = useState(false);
  const boxRef = useRef<HTMLDivElement>(null);
  const buttonRef = useRef<HTMLButtonElement>(null);

  const close = () => {
    setOpen(false);
    buttonRef.current?.focus();
  };

  useEffect(() => {
    if (!open) return;
    const onPointer = (e: PointerEvent) => {
      if (!boxRef.current?.contains(e.target as Node)) setOpen(false);
    };
    document.addEventListener('pointerdown', onPointer);
    return () => document.removeEventListener('pointerdown', onPointer);
  }, [open]);

  return (
    <div
      className={['gv-crit', className].filter(Boolean).join(' ')}
      ref={boxRef}
      onKeyDown={(e) => {
        if (e.key !== 'Escape' || !open) return;
        e.stopPropagation();
        close();
      }}
      // Tabbing out of the panel closes it, so it never covers the control that now has focus.
      onBlur={(e) => {
        if (e.relatedTarget && !boxRef.current?.contains(e.relatedTarget)) setOpen(false);
      }}
    >
      <button
        type="button"
        ref={buttonRef}
        className="gv-crit__box"
        aria-expanded={open}
        aria-controls={open ? id : undefined}
        aria-describedby={error ? `${id}-error` : undefined}
        onClick={() => setOpen((o) => !o)}
      >
        <span className="gv-crit__label">{label}</span> <span className="gv-crit__value">{value}</span>
      </button>
      {open && (
        <div className="gv-crit__panel" id={id} role="group" aria-label={label}>
          {children}
          <Button onClick={close}>Done</Button>
        </div>
      )}
      {error && (
        <p className="ui-field__error gv-crit__error" id={`${id}-error`} role="alert">
          {error}
        </p>
      )}
    </div>
  );
}
