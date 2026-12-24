// Dependency injection for the service layer. This is not global state:
// it only decides which ProfileApi (mock or HTTP) the hooks talk to.

import { createContext, useContext, type ReactNode } from 'react';
import type { ProfileApi } from './profileApi';

const ProfileApiContext = createContext<ProfileApi | null>(null);

export function ProfileApiProvider({ api, children }: { api: ProfileApi; children?: ReactNode }) {
  return <ProfileApiContext.Provider value={api}>{children}</ProfileApiContext.Provider>;
}

// eslint-disable-next-line react-refresh/only-export-components -- hook belongs with its provider
export function useProfileApi(): ProfileApi {
  const api = useContext(ProfileApiContext);
  if (!api) throw new Error('useProfileApi must be used inside <ProfileApiProvider>');
  return api;
}
