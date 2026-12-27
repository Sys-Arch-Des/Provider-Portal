// Shared by the account tests.
import type { ReactNode } from 'react';
import { vi } from 'vitest';
import { SessionStore } from '../../services/http/sessionStore';
import { createProviderSession } from './providerSession';
import { ToastProvider } from '../../components/common/Toast';
import { AccountServiceProvider } from './services/AccountServiceContext';
import type { AccountService } from './services/accountService';
import { ProviderSessionProvider } from './services/ProviderSessionContext';
import type { BusinessDetails, RegistrationForm } from './registration';

export const validForm: RegistrationForm = {
  companyName: 'River Hotel',
  address: '21 River Road',
  countryOfResidence: 'VN',
  email: 'frontdesk@example.com',
  phone: '+84912345678',
  password: 'Room2026!',
  confirmPassword: 'Room2026!',
};

export const validDetails: BusinessDetails = {
  companyName: validForm.companyName,
  address: validForm.address,
  countryOfResidence: validForm.countryOfResidence,
  phone: validForm.phone,
};

export function stubService() {
  return {
    register: vi.fn<AccountService['register']>(),
    activate: vi.fn<AccountService['activate']>(),
    resend: vi.fn<AccountService['resend']>(),
    signOut: vi.fn<AccountService['signOut']>(),
    signIn: vi.fn<AccountService['signIn']>(),
    refreshSession: vi.fn<AccountService['refreshSession']>(),
    startGoogle: vi.fn<AccountService['startGoogle']>(),
    exchangeGoogleCode: vi.fn<AccountService['exchangeGoogleCode']>(),
    registerWithGoogle: vi.fn<AccountService['registerWithGoogle']>(),
  };
}

export function withService(service: AccountService) {
  const session = createProviderSession(new SessionStore(), service);
  return function Wrapper({ children }: { children: ReactNode }) {
    return (
      <AccountServiceProvider service={service}>
        <ProviderSessionProvider session={session}>
          <ToastProvider>{children}</ToastProvider>
        </ProviderSessionProvider>
      </AccountServiceProvider>
    );
  };
}
