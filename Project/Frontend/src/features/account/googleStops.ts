// Why a Google sign-in cannot go on, by the error code of Account Service, and what the page says about it.
import { AccountError } from './services/accountService';

export interface GoogleStop {
  title: string;
  description: string;
  /** False when another try with the same Google account would end the same way. */
  canRetry: boolean;
}

const EXPIRED: GoogleStop = {
  title: 'This Google sign-in has expired',
  description: 'It took too long, or the page was reloaded. Start again to continue.',
  canRetry: true,
};

const FAILED: GoogleStop = {
  title: 'We couldn’t confirm your Google account',
  description: 'Try again, and check that Google has verified the email address of that account.',
  canRetry: true,
};

const stops = new Map<string, GoogleStop>([
  ['GOOGLE_SIGN_IN_CANCELLED', {
    title: 'Google sign-in was cancelled',
    description: 'Nothing was changed. Try again, or sign in with your email or phone.',
    canRetry: true,
  }],
  ['GOOGLE_SIGN_IN_EXPIRED', EXPIRED],
  ['GOOGLE_SIGN_IN_FAILED', FAILED],
  ['GOOGLE_SIGN_IN_UNAVAILABLE', {
    title: 'Google sign-in is not available right now',
    description: 'Try again in a few minutes, or sign in with your email or phone.',
    canRetry: true,
  }],
  ['GOOGLE_EMAIL_IN_USE', {
    title: 'You already have an account',
    description: 'An account already uses the email of this Google account. Sign in the way you registered.',
    canRetry: false,
  }],
  // The first submission is still being saved, so the server refused different details.
  ['IDEMPOTENCY_CONFLICT', {
    title: 'Your registration is not finished yet',
    description: 'We kept the details you sent first. Continue with Google to finish with them. You can change them later in your profile.',
    canRetry: true,
  }],
]);

/** For the error in the address. Anyone can write one there, so an unknown code gets the general words. */
export function stopForAnswer(error: string | null): GoogleStop {
  return error === null ? EXPIRED : stops.get(error) ?? FAILED;
}

/** For a failed request. Undefined when sending the same request again can still work. */
export function stopForFailure(failure: unknown): GoogleStop | undefined {
  return failure instanceof AccountError ? stops.get(failure.code) : undefined;
}
