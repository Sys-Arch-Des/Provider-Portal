import { describe, expect, it } from 'vitest';
import type { ProfileView } from '../types';
import { toSignInMethods } from './useSignInMethods';

const PROFILE = {
  authType: 'LOCAL',
  ssoProvider: null,
  email: 'front@lotusriverside.example',
  phoneCountryCode: '+84',
  phoneNumber: '905123456',
} as ProfileView;

describe('toSignInMethods', () => {
  it('formats the phone and treats a password account as not connected to Google', () => {
    expect(toSignInMethods(PROFILE)).toEqual({
      authType: 'LOCAL',
      ssoProvider: null,
      email: 'front@lotusriverside.example',
      phone: '+84 905 123 456',
      googleConnected: false,
    });
  });

  it('gives no phone when none is saved', () => {
    expect(toSignInMethods({ ...PROFILE, phoneNumber: '' }).phone).toBeNull();
  });

  it('counts Google as connected only for Google SSO accounts', () => {
    expect(toSignInMethods({ ...PROFILE, authType: 'SSO', ssoProvider: 'GOOGLE' }).googleConnected).toBe(true);
    expect(toSignInMethods({ ...PROFILE, authType: 'SSO', ssoProvider: 'MICROSOFT' }).googleConnected).toBe(false);
  });
});
