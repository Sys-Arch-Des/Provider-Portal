// Service layer (FE-L04): all backend communication for the profile page.
// Hooks depend on the ProfileApi interface only, so the mock and the real
// HTTP implementation are interchangeable.

import { HttpError } from '../../../shared/http/httpClient';

/**
 * The contract both the mock and the HTTP implementation follow.
 * Hooks only ever call these methods.
 *
 * @typedef {object} ProfileApi
 * @property {(signal?: AbortSignal) => Promise<import('../types').ProfileView>} getProfile
 * @property {(patch: import('../types').ProfilePatchRequest, opts: { version: number, idempotencyKey: string }) => Promise<import('../types').ProfileView>} updateProfile
 *   Saves permitted fields. `version` goes in If-Match; reuse `idempotencyKey` when retrying the same edit.
 *   If countryOfResidence moves the account to another shard, the backend migrates it
 *   synchronously and still answers 200 with the saved ProfileView (design §6, decision G6).
 * @property {(file: File) => Promise<import('../types').LogoView>} uploadLogo
 * @property {(signal?: AbortSignal) => Promise<import('../types').Country[]>} getCountries
 * @property {(signal?: AbortSignal) => Promise<import('../types').GuestPreviewStats>} getGuestPreview
 * @property {(signal?: AbortSignal) => Promise<import('../types').PartnerSharing | null>} getPartnerSharing
 */

export function toProfileApiError(err) {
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

export function isProfileApiError(err) {
  return typeof err === 'object' && err !== null && 'code' in err && 'status' in err;
}

/**
 * @param {import('../../../shared/http/httpClient').HttpClient} http
 * @returns {ProfileApi}
 */
export function createHttpProfileApi(http) {
  return {
    getProfile: (signal) => http.get('/api/v1/providers/me/profile', { signal }),

    updateProfile: (patch, { version, idempotencyKey }) =>
      http.patch('/api/v1/providers/me/profile', {
        body: patch,
        headers: { 'If-Match': String(version), 'Idempotency-Key': idempotencyKey },
      }),

    uploadLogo: (file) => {
      const form = new FormData();
      form.append('file', file);
      return http.put('/api/v1/providers/me/logo', { body: form });
    },

    getCountries: (signal) => http.get('/api/v1/reference/countries', { signal }),

    // [GUESS] not in the design's endpoint table yet; see README.
    getGuestPreview: (signal) => http.get('/api/v1/providers/me/guest-preview', { signal }),

    // [GUESS] owned by the partner-sharing feature; see README.
    getPartnerSharing: (signal) => http.get('/api/v1/providers/me/partner-sharing', { signal }),
  };
}
