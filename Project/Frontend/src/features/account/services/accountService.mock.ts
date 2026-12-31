import { ApiError } from '../../../services/http/httpClient';
import { AccountError, type AccountService, type ActivationLink, type Credentials, type ResendResult } from './accountService';
import { normalizePhone, validateDetails, validateRegistration } from '../registration';

const ACTIVATION_LIFETIME = 24 * 60 * 60 * 1000;
const RESEND_DELAY = 60 * 1000;
const GOOGLE_FORM_LIFETIME = 30 * 60 * 1000;
const NEW_GOOGLE_EMAIL = 'new.provider@example.com';
const DEMO_ACCOUNT: Credentials = { identifier: 'demo@example.com', password: 'Room2026!' };

interface MockChallenge {
  token: string;
  expiresAt: number;
}

interface MockAccount {
  accountId: string;
  registrationKey: string;
  email: string;
  phone: string;
  password: string;
  version: number;
  active: boolean;
  nextResendAt: number;
  challenges: Map<number, MockChallenge>;
  resendResults: Map<string, ResendResult>;
}

export function createMockAccountService(now: () => number = () => Date.now()): AccountService {
  const accounts = new Map<string, MockAccount>();
  const attempts = new Map<string, MockAccount>();
  const refreshTokens = new Set<string>();
  const googleForms = new Map<string, number>();
  let newGoogleProviderRegistered = false;
  accounts.set('demo', {
    accountId: 'demo',
    registrationKey: 'demo',
    email: DEMO_ACCOUNT.identifier,
    phone: '+84900000000',
    password: DEMO_ACCOUNT.password,
    version: 0,
    active: true,
    nextResendAt: 0,
    challenges: new Map(),
    resendResults: new Map(),
  });

  function issueTokens() {
    const refreshToken = crypto.randomUUID();
    refreshTokens.add(refreshToken);
    return { accessToken: crypto.randomUUID(), refreshToken };
  }

  function issueChallenge(account: MockAccount, issuedAt: number) {
    account.version += 1;
    account.challenges.set(account.version, {
      token: crypto.randomUUID(),
      expiresAt: issuedAt + ACTIVATION_LIFETIME,
    });
  }

  function findAccount(accountId: string) {
    const account = accounts.get(accountId);
    if (!account) throw new AccountError(404, 'This activation link is invalid.');
    return account;
  }

  function verifyLink(account: MockAccount, link: ActivationLink) {
    const challenge = account.challenges.get(link.version);
    if (!challenge || challenge.token !== link.token) {
      throw new AccountError(404, 'This activation link is invalid.');
    }
    return challenge;
  }

  const googleExpired = () => new AccountError(401, 'This Google sign-in has expired. Start again.', [], 'GOOGLE_SIGN_IN_EXPIRED');

  return {
    async register(form, registrationKey) {
      const fieldErrors = Object.entries(validateRegistration(form)).map(([field, message]) => ({ field, message }));
      if (fieldErrors.length) throw new AccountError(400, 'Check the highlighted fields.', fieldErrors);

      const email = form.email.trim().toLowerCase();
      const phone = normalizePhone(form.phone, form.countryOfResidence);
      const previous = attempts.get(registrationKey);
      if (previous) {
        if (previous.email !== email || previous.phone !== phone) {
          throw new AccountError(409, 'Start a new registration after changing your details.');
        }
        return { accountId: previous.accountId, status: previous.active ? 'ACTIVE' : 'PENDING_ACTIVATION' };
      }

      for (const account of accounts.values()) {
        if (account.email === email) {
          throw new AccountError(409, 'This email is already registered.', [
            { field: 'email', message: 'This email is already registered.' },
          ], 'IDENTIFIER_IN_USE');
        }
        if (account.phone === phone) {
          throw new AccountError(409, 'This phone number is already registered.', [
            { field: 'phone', message: 'This phone number is already registered.' },
          ], 'IDENTIFIER_IN_USE');
        }
      }

      const registeredAt = now();
      const account: MockAccount = {
        accountId: crypto.randomUUID(),
        registrationKey,
        email,
        phone,
        password: form.password,
        version: 0,
        active: false,
        nextResendAt: registeredAt + RESEND_DELAY,
        challenges: new Map(),
        resendResults: new Map(),
      };
      issueChallenge(account, registeredAt);
      accounts.set(account.accountId, account);
      attempts.set(registrationKey, account);
      return { accountId: account.accountId, status: 'PENDING_ACTIVATION' };
    },

    async activate(link) {
      const account = findAccount(link.accountId);
      const challenge = verifyLink(account, link);
      if (link.version !== account.version) throw new AccountError(410, 'This activation link has been replaced.');
      if (account.active) return { status: 'ALREADY_ACTIVE' };
      if (challenge.expiresAt <= now()) throw new AccountError(410, 'This activation link has expired.');
      account.active = true;
      return { status: 'ACTIVE' };
    },

    async resend(request, idempotencyKey) {
      const account = findAccount(request.accountId);
      if ('registrationKey' in request) {
        if (request.registrationKey !== account.registrationKey) {
          throw new AccountError(404, 'The registration could not be found.');
        }
      } else {
        verifyLink(account, request);
      }

      const previous = account.resendResults.get(idempotencyKey);
      if (previous) return previous;
      if (account.active) return { status: 'ACTIVE', sendId: null };
      if ('version' in request && request.version !== account.version) {
        throw new AccountError(410, 'A newer activation link has already been sent.');
      }

      const sentAt = now();
      if (sentAt < account.nextResendAt) {
        throw new AccountError(429, 'Wait one minute between activation emails.');
      }
      const challenge = account.challenges.get(account.version);
      if (!challenge || challenge.expiresAt <= sentAt) issueChallenge(account, sentAt);
      account.nextResendAt = sentAt + RESEND_DELAY;
      const result: ResendResult = { status: 'PENDING_ACTIVATION', sendId: crypto.randomUUID() };
      account.resendResults.set(idempotencyKey, result);
      return result;
    },

    async signOut(refreshToken) {
      refreshTokens.delete(refreshToken);
    },

    async signIn({ identifier, password }) {
      const name = identifier.trim().toLowerCase();
      const account = [...accounts.values()].find(({ email, phone }) => email === name || phone === name);
      if (!account?.active || account.password !== password) {
        // The same words as Account Service, so the page looks the same with the mock.
        throw new AccountError(401, 'We couldn\'t sign you in. Check your details. After several failed attempts, ' +
          'wait five minutes before trying again.', [], 'SIGN_IN_REJECTED');
      }
      return issueTokens();
    },

    async refreshSession(refreshToken) {
      if (!refreshTokens.delete(refreshToken)) {
        throw new ApiError(401, { code: 'INVALID_SESSION', message: 'Sign in again.', retryable: false });
      }
      return issueTokens();
    },

    async startGoogle() {
      return '/sign-in/google';
    },

    sampleGoogleAnswers: [
      { label: 'A returning provider', hash: '#code=returning' },
      { label: 'A new provider', hash: '#code=new' },
      { label: 'A new provider whose email has an account', hash: '#code=email-in-use' },
      { label: 'The provider cancels', hash: '#error=GOOGLE_SIGN_IN_CANCELLED' },
      { label: 'The provider takes too long', hash: '#code=expired' },
      { label: 'Google can’t confirm the account', hash: '#error=GOOGLE_SIGN_IN_FAILED' },
      { label: 'Google is unavailable', hash: '#error=GOOGLE_SIGN_IN_UNAVAILABLE' },
    ],

    async exchangeGoogleCode(code) {
      if (code === 'returning' || (code === 'new' && newGoogleProviderRegistered)) return issueTokens();
      if (code === 'email-in-use') {
        throw new AccountError(409, 'An account already uses this email. Sign in the way you registered.', [],
          'GOOGLE_EMAIL_IN_USE');
      }
      if (code !== 'new') throw googleExpired();
      const registrationToken = crypto.randomUUID();
      googleForms.set(registrationToken, now() + GOOGLE_FORM_LIFETIME);
      return { registrationToken, email: NEW_GOOGLE_EMAIL };
    },

    async registerWithGoogle(registrationToken, details) {
      const fieldErrors = Object.entries(validateDetails(details)).map(([field, message]) => ({ field, message }));
      if (fieldErrors.length) throw new AccountError(400, 'Check the highlighted fields.', fieldErrors);
      if ((googleForms.get(registrationToken) ?? 0) <= now()) throw googleExpired();
      newGoogleProviderRegistered = true;
      return issueTokens();
    },

    demoAccount: DEMO_ACCOUNT,

    previewActivation(accountId) {
      const account = accounts.get(accountId);
      const challenge = account?.challenges.get(account.version);
      if (!account || !challenge) return undefined;
      const params = new URLSearchParams({
        accountId,
        version: String(account.version),
        token: challenge.token,
      });
      return `/activate?${params.toString()}`;
    },
  };
}
