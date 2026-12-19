// Service layer (FE-L04): all backend communication for the profile page.
// Hooks depend on the ProfileApi interface only, so the mock and the real
// HTTP implementation are interchangeable.

import { HttpError, type HttpClient } from '../../../services/http/httpClient';
import type {
  Country,
  GuestPreviewStats,
  LogoView,
  PartnerSharing,
  ProfileApiError,
  ProfilePatchRequest,
  ProfileView,
  SignInSettings,
} from '../types';

export interface UpdateProfileOptions {
  /** Sent as If-Match. */
  version: number;
  /** Reuse when retrying the same edit. */
  idempotencyKey: string;
}

/**
 * The contract both the mock and the HTTP implementation follow.
 * Hooks only ever call these methods.
 */
export interface ProfileApi {
  getProfile(signal?: AbortSignal): Promise<ProfileView>;
  /**
   * Saves permitted fields. If countryOfResidence moves the account to another shard,
   * the backend migrates it synchronously and still answers 200 with the saved
   * ProfileView (design §6, decision G6).
   */
  updateProfile(patch: ProfilePatchRequest, opts: UpdateProfileOptions): Promise<ProfileView>;
  uploadLogo(file: File): Promise<LogoView>;
  getCountries(signal?: AbortSignal): Promise<Country[]>;
  getGuestPreview(signal?: AbortSignal): Promise<GuestPreviewStats>;
  getPartnerSharing(signal?: AbortSignal): Promise<PartnerSharing | null>;
  /** Password, linked Google account and signed-in devices ("Password and sign-in"). */
  getSignInSettings(signal?: AbortSignal): Promise<SignInSettings>;
  /** Ends one device's session straight away. The current session cannot be ended here. */
  signOutSession(sessionId: string): Promise<void>;
  /** Ends every session except the current one. */
  signOutOtherSessions(): Promise<void>;
}

export function toProfileApiError(err: unknown): ProfileApiError {
  if (err instanceof HttpError) {
    return {
      status: err.status,
      code: err.body?.code ?? 'HTTP_ERROR',
      message: err.body?.message ?? err.message,
      retryable: err.body?.retryable ?? err.status >= 500,
      fieldErrors: err.body?.fieldErrors ?? [],
    };
  }
  if (isProfileApiError(err)) return err;
  return {
    status: 0,
    code: 'NETWORK_ERROR',
    message: 'Could not reach the server.',
    retryable: true,
    fieldErrors: [],
  };
}

export function isProfileApiError(err: unknown): err is ProfileApiError {
  return typeof err === 'object' && err !== null && 'code' in err && 'status' in err;
}

export function createHttpProfileApi(http: HttpClient): ProfileApi {
  return {
    getProfile: (signal) => http.get<ProfileView>('/api/v1/providers/me/profile', { signal }),

    updateProfile: (patch, { version, idempotencyKey }) =>
      http.patch<ProfileView>('/api/v1/providers/me/profile', {
        body: patch,
        headers: { 'If-Match': String(version), 'Idempotency-Key': idempotencyKey },
      }),

    uploadLogo: (file) => {
      const form = new FormData();
      form.append('file', file);
      return http.put<LogoView>('/api/v1/providers/me/logo', { body: form });
    },

    getCountries: (signal) => http.get<Country[]>('/api/v1/reference/countries', { signal }),

    // [GUESS] not in the design's endpoint table yet; see README.
    getGuestPreview: (signal) => http.get<GuestPreviewStats>('/api/v1/providers/me/guest-preview', { signal }),

    // [GUESS] owned by the partner-sharing feature; see README.
    getPartnerSharing: (signal) =>
      http.get<PartnerSharing | null>('/api/v1/providers/me/partner-sharing', { signal }),

    // [GUESS] sign-in endpoints are not in the design's endpoint table yet; see README.
    getSignInSettings: (signal) => http.get<SignInSettings>('/api/v1/providers/me/sign-in', { signal }),
    signOutSession: (sessionId) =>
      http.delete<void>(`/api/v1/providers/me/sessions/${encodeURIComponent(sessionId)}`),
    signOutOtherSessions: () => http.delete<void>('/api/v1/providers/me/sessions?scope=others'),
  };
}
