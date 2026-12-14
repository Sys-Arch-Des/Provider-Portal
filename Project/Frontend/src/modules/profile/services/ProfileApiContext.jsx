// Dependency injection for the service layer. This is not global state:
// it only decides which ProfileApi (mock or HTTP) the hooks talk to.

import { createContext, useContext } from 'react';

const ProfileApiContext = createContext(null);

export function ProfileApiProvider({ api, children }) {
  return <ProfileApiContext.Provider value={api}>{children}</ProfileApiContext.Provider>;
}

export function useProfileApi() {
  const api = useContext(ProfileApiContext);
  if (!api) throw new Error('useProfileApi must be used inside <ProfileApiProvider>');
  return api;
}
