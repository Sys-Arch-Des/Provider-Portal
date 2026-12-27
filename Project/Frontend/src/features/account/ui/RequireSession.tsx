// Route guard: portal pages open only while signed in. Also runs when a session ends while a page is open.
import { useState } from 'react';
import { Navigate, Outlet, useLocation } from 'react-router';
import { useSessionStatus } from '../hooks/useSessionStatus';

export function RequireSession() {
  const status = useSessionStatus();
  const { pathname, search, hash } = useLocation();
  const [openedSignedIn] = useState(status === 'active');
  if (status !== 'active') {
    // After "Sign out" the next sign-in starts at the portal home. Otherwise it returns to the page asked for.
    const signedOutHere = openedSignedIn && status === 'signed-out';
    return <Navigate to="/sign-in" replace state={signedOutHere ? null : { from: pathname + search + hash }} />;
  }
  return <Outlet />;
}
