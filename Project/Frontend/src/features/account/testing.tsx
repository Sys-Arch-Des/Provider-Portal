// Shared by the account tests.
import type { ReactNode } from 'react';
import { ToastProvider } from '../../components/common/Toast';
import { AccountServiceProvider } from './services/AccountServiceContext';
import type { AccountService } from './services/accountService';
import type { RegistrationForm } from './registration';

export const validForm: RegistrationForm = {
  companyName: 'River Hotel',
  address: '21 River Road',
  countryOfResidence: 'VN',
  email: 'frontdesk@example.com',
  phone: '+84912345678',
  password: 'Room2026!',
  confirmPassword: 'Room2026!',
};

export function withService(service: AccountService) {
  return function Wrapper({ children }: { children: ReactNode }) {
    return <AccountServiceProvider service={service}><ToastProvider>{children}</ToastProvider></AccountServiceProvider>;
  };
}
