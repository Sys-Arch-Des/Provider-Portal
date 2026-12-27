// Lets the Profile page update the account name in the portal header after it loads or saves the profile.
import { createContext, useContext, type ReactNode } from 'react';

type ShowAccountName = (name: string) => void;

// Outside the portal layout there is no header to update.
const AccountNameContext = createContext<ShowAccountName>(() => {});

export function AccountNameProvider({ onChange, children }: { onChange: ShowAccountName; children?: ReactNode }) {
  return <AccountNameContext.Provider value={onChange}>{children}</AccountNameContext.Provider>;
}

// eslint-disable-next-line react-refresh/only-export-components -- hook belongs with its provider
export function useShowAccountName(): ShowAccountName {
  return useContext(AccountNameContext);
}
