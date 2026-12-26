import { Button } from '../../../components/common/Button';
import { useStartGoogle } from '../hooks/useStartGoogle';

export interface GoogleButtonProps {
  label: string;
  /** The portal page to open once signed in. */
  returnTo?: string;
  variant?: 'primary' | 'secondary';
}

export function GoogleButton({ label, returnTo = '/', variant }: GoogleButtonProps) {
  const { busy, start } = useStartGoogle(returnTo);
  return (
    <Button variant={variant} aria-busy={busy || undefined} aria-disabled={busy || undefined} onClick={() => void start()}>
      {label}
    </Button>
  );
}
