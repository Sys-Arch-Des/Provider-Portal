// Public surface of the account module (SRS 2.1 Registration, 2.2 Sign in).
export { AccountLayout } from './ui/AccountLayout';
export { RegisterPage } from './ui/RegisterPage';
export { ActivationPage } from './ui/ActivationPage';
export { SignInPage } from './ui/SignInPage';
export { GoogleSignInPage } from './ui/GoogleSignInPage';
export { RequireSession } from './ui/RequireSession';
export { SignOutButton } from './ui/SignOutButton';
export { AccountServiceProvider } from './services/AccountServiceContext';
export { ProviderSessionProvider } from './services/ProviderSessionContext';
export { createProviderSession } from './providerSession';
export { createHttpAccountService } from './services/accountService';
export { createMockAccountService } from './services/accountService.mock';
export type { AccountService } from './services/accountService';
