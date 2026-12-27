import { Button } from '../../../components/common/Button';
import { useToast } from '../../../components/common/Toast';

/** In the design, but there is no Google sign-in API yet, so it says so (as on the Password and sign-in page). */
export function GoogleButton({ label }: { label: string }) {
  const toast = useToast();
  return (
    <Button onClick={() => toast.show({ message: 'Google sign-in is not available yet.', tone: 'info' })}>{label}</Button>
  );
}
