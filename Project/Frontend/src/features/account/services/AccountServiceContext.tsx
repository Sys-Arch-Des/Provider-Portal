// Dependency injection for the service layer: decides which AccountService (mock or HTTP) the hooks use.
import { createContext, useContext, type ReactNode } from 'react';
import type { AccountService } from './accountService';

const AccountServiceContext = createContext<AccountService | null>(null);

export function AccountServiceProvider({ service, children }: { service: AccountService; children?: ReactNode }) {
  return <AccountServiceContext.Provider value={service}>{children}</AccountServiceContext.Provider>;
}

// eslint-disable-next-line react-refresh/only-export-components -- hook belongs with its provider
export function useAccountService(): AccountService {
  const service = useContext(AccountServiceContext);
  if (!service) throw new Error('useAccountService must be used inside <AccountServiceProvider>');
  return service;
}
