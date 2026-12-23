// Route guard: portal pages open only while signed in. Also runs when a session ends while a page is open.
import { Navigate, Outlet, useLocation } from 'react-router';
import { useSessionStatus } from '../hooks/useSessionStatus';

export function RequireSession() {
  const status = useSessionStatus();
  const { pathname, search, hash } = useLocation();
  if (status !== 'active') return <Navigate to="/sign-in" replace state={{ from: pathname + search + hash }} />;
  return <Outlet />;
}
