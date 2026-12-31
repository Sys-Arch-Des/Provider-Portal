// Headless: whether the provider still has to choose a type of property. Registration does not ask for it, and Search
// hides the rooms of a provider without one (#290).
import { useEffect, useState } from 'react';
import { useProfileApi } from '../services/ProfileApiContext';

/** False while loading, or when the profile could not be loaded. */
export function useNeedsCategory(): boolean {
  const api = useProfileApi();
  const [needsCategory, setNeedsCategory] = useState(false);

  useEffect(() => {
    const ctrl = new AbortController();
    api.getProfile(ctrl.signal).then(
      (profile) => {
        if (!ctrl.signal.aborted) setNeedsCategory(profile.category === null);
      },
      () => {
        // Only a reminder: the page works without it and reports its own errors.
      },
    );
    return () => ctrl.abort();
  }, [api]);

  return needsCategory;
}
