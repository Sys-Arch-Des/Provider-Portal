// Display names for SSO providers, shared by the Profile and "Password and sign-in" pages.
import type { ProfileView } from './types';

const SSO_NAME: Record<NonNullable<ProfileView['ssoProvider']>, string> = {
  GOOGLE: 'Google',
  MICROSOFT: 'Microsoft',
  FACEBOOK: 'Facebook',
};

/** "Google", or "single sign-on" when the provider is unknown. */
export function ssoName(provider: ProfileView['ssoProvider']): string {
  return provider ? SSO_NAME[provider] : 'single sign-on';
}
