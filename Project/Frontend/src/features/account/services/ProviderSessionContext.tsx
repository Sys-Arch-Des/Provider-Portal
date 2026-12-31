import { createContext, useContext, type ReactNode } from 'react';
import type { ProviderSession } from '../providerSession';

const ProviderSessionContext = createContext<ProviderSession | null>(null);

export function ProviderSessionProvider({ session, children }: { session: ProviderSession; children?: ReactNode }) {
  return <ProviderSessionContext.Provider value={session}>{children}</ProviderSessionContext.Provider>;
}

// eslint-disable-next-line react-refresh/only-export-components -- hook belongs with its provider
export function useProviderSession(): ProviderSession {
  const session = useContext(ProviderSessionContext);
  if (!session) throw new Error('useProviderSession must be used inside <ProviderSessionProvider>');
  return session;
}
