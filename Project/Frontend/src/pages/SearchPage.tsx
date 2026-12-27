import { Navigate, useLocation } from 'react-router';

/** Search and Guest view are one page in Figma, so the old address opens Guest view with the same search. */
export function SearchPage() {
  const { search } = useLocation();
  return <Navigate to={`/guest-view${search}`} replace />;
}
