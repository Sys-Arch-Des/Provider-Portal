// In-memory ProfileApi for building the UI before account-service exists.
// It mimics the backend rules the page must handle:
//  - If-Match version check            -> 409 VERSION_CONFLICT
//  - email is read-only                -> 403 FIELD_NOT_EDITABLE
//  - phone uniqueness                  -> 409 PHONE_ALREADY_USED
//  - country change across shards      -> slower save (simulated migration), still 200
//  - logo type / size checks           -> 415 / 413
// Use failNextSave() to demo 423 ACCOUNT_MIGRATING or 503 MIGRATION_TEMPORARILY_UNAVAILABLE.

import type { Country, LogoView, ProfileApiError, ProfileView } from '../types';
import type { ProfileApi } from './profileApi';

// Shard map from design §3.1: the squad countries are Vietnam (s1) and the USA (s2); s3 holds any other country.
const SHARD_BY_COUNTRY: Record<string, string> = { VN: 's1', US: 's2' };
const shardOf = (country: string): string => SHARD_BY_COUNTRY[country] ?? 's3';

const COUNTRIES: Country[] = [
  { code: 'VN', name: 'Vietnam', dialCode: '+84' },
  { code: 'US', name: 'United States', dialCode: '+1' },
];

const TAKEN_PHONES = new Set(['+84900000000']);

const ALLOWED_LOGO_TYPES = ['image/jpeg', 'image/png', 'image/webp'];
const MAX_LOGO_BYTES = 5 * 1024 * 1024; // [GUESS] design §5.2

export type MockFailure = 'ACCOUNT_MIGRATING' | 'MIGRATION_TEMPORARILY_UNAVAILABLE';

/** ProfileApi plus hooks to trigger the error paths by hand. */
export interface MockProfileApi extends ProfileApi {
  failNextSave(code: MockFailure): void;
  simulateConcurrentEdit(): void;
  currentShard(): string;
}

const sleep = (ms: number) => new Promise<void>((r) => setTimeout(r, ms));
const apiError = (
  status: number,
  code: string,
  message: string,
  extra: Partial<ProfileApiError> = {},
): ProfileApiError => ({
  status,
  code,
  message,
  retryable: false,
  fieldErrors: [],
  ...extra,
});

/** seed overrides the starting account, e.g. { authType: 'SSO', ssoProvider: 'GOOGLE' } for an SSO account. */
export function createMockProfileApi(
  latencyMs = 400,
  seed: Partial<Pick<ProfileView, 'authType' | 'ssoProvider'>> = {},
): MockProfileApi {
  let profile: ProfileView = {
    accountId: 'acc_7f3c',
    version: 3,
    authType: 'LOCAL',
    ssoProvider: null,
    email: 'front@lotusriverside.example',
    // Text fields start empty so the form shows its example placeholders.
    companyName: '',
    displayName: 'Lotus Riverside Hotel',
    phoneCountryCode: '+84',
    phoneNumber: '',
    countryOfResidence: 'VN',
    addressLine: '',
    city: '',
    category: 'HOTEL',
    logo: null,
    editableFields: ['companyName', 'phone', 'countryOfResidence', 'addressLine', 'city', 'category'],

    ...seed,
  };
  let shard = shardOf(profile.countryOfResidence);
  let pendingFailure: MockFailure | null = null;
  const replies = new Map<string, ProfileView>(); // idempotency store

  return {
    async getProfile() {
      await sleep(latencyMs);
      return structuredClone(profile);
    },

    async updateProfile(patch, { version, idempotencyKey }) {
      await sleep(latencyMs);

      const replay = replies.get(idempotencyKey);
      if (replay) return structuredClone(replay);

      if (pendingFailure === 'ACCOUNT_MIGRATING') {
        pendingFailure = null;
        throw apiError(423, 'ACCOUNT_MIGRATING', 'Your account is being moved.', { retryable: true });
      }
      if (pendingFailure === 'MIGRATION_TEMPORARILY_UNAVAILABLE') {
        pendingFailure = null;
        throw apiError(503, 'MIGRATION_TEMPORARILY_UNAVAILABLE', 'Nothing was changed.', {
          retryable: true,
        });
      }
      if (version !== profile.version) {
        throw apiError(409, 'VERSION_CONFLICT', 'The profile was changed somewhere else.');
      }
      if ('email' in patch) {
        throw apiError(403, 'FIELD_NOT_EDITABLE', 'Email cannot be changed here.');
      }
      if (patch.phoneCountryCode !== undefined || patch.phoneNumber !== undefined) {
        const e164 =
          (patch.phoneCountryCode ?? profile.phoneCountryCode) + (patch.phoneNumber ?? profile.phoneNumber);
        if (TAKEN_PHONES.has(e164)) {
          throw apiError(409, 'PHONE_ALREADY_USED', 'This phone number is used by another account.', {
            fieldErrors: [{ field: 'phone', message: 'This phone number is used by another account.' }],
          });
        }
      }

      const next: ProfileView = { ...profile, ...patch, version: profile.version + 1 };
      const targetShard = shardOf(next.countryOfResidence);
      if (targetShard !== shard) {
        // Simulated synchronous migration (design §6): copy, flip directory, stub source.
        await sleep(latencyMs * 3);
        console.info(`[mock account-service] migrated ${profile.accountId}: ${shard} -> ${targetShard}`);
        shard = targetShard;
      }
      profile = next;
      replies.set(idempotencyKey, structuredClone(next));
      return structuredClone(next);
    },

    async uploadLogo(file) {
      await sleep(latencyMs * 2);
      if (!ALLOWED_LOGO_TYPES.includes(file.type)) {
        throw apiError(415, 'UNSUPPORTED_IMAGE_TYPE', 'Use a JPEG, PNG or WebP image.');
      }
      if (file.size > MAX_LOGO_BYTES) {
        throw apiError(413, 'IMAGE_TOO_LARGE', 'The image must be 5 MB or smaller.');
      }
      // The real backend stores a WebP that fits in 256x256; the mock just shows the file.
      const logo: LogoView = { url: URL.createObjectURL(file), width: 256, height: 256, sizeBytes: file.size };
      profile = { ...profile, logo }; // logo is its own resource: no profile version bump
      return logo;
    },

    async getCountries() {
      await sleep(latencyMs / 2);
      return COUNTRIES;
    },

    async getGuestPreview() {
      await sleep(latencyMs);
      return {
        photoUrl: null,
        rating: 4.6,
        reviewCount: 212,
        amenities: ['Free Wi-Fi', 'Private bathroom', 'Air conditioning'],
        fromPrice: { amount: 1_200_000, currency: 'VND' },
      };
    },

    async getGuestPreviewReviews() {
      await sleep(latencyMs);
      return { rating: 4.6, reviewCount: 212 };
    },

    async getGuestPreviewRooms() {
      await sleep(latencyMs);
      return {
        photoUrl: null,
        amenities: ['Free Wi-Fi', 'Private bathroom', 'Air conditioning'],
        fromPrice: { amount: 1_200_000, currency: 'VND' },
      };
    },

    async getPartnerSharing() {
      await sleep(latencyMs);
      return {
        status: 'ACTIVE',
        validFrom: '2026-12-01',
        validUntil: '2027-11-30',
        annualFee: { amount: 20000, currency: 'USD' },
      };
    },

    failNextSave(code) {
      pendingFailure = code;
    },
    simulateConcurrentEdit() {
      profile = { ...profile, version: profile.version + 1 };
    },
    currentShard: () => shard,
  };
}
