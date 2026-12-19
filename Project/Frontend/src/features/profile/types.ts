import type { Money } from '../../utils/money';

// Shapes and constants for the Provider profile feature (SRS 2.3).
// Shapes follow design/profile-rooms/profile-rooms-design.md §4.3 (ProfileView,
// ProfilePatchRequest, LogoView). Enum values follow api-contract.md §1.

export type ProviderCategory = 'RESORT' | 'HOTEL' | 'MOTEL_HOSTEL' | 'HOMESTAY';

export interface Option<V extends string = string> {
  value: V;
  label: string;
}

export const PROVIDER_CATEGORIES: Option<ProviderCategory>[] = [
  { value: 'RESORT', label: 'Resort' },
  { value: 'HOTEL', label: 'Hotel' },
  { value: 'MOTEL_HOSTEL', label: 'Motel or hostel' },
  { value: 'HOMESTAY', label: 'Homestay' },
];

/** Fields the backend may let the caller edit (allowed-edit matrix, design §5.3). */
export type EditableField = 'companyName' | 'phone' | 'countryOfResidence' | 'addressLine' | 'city' | 'category';

export interface LogoView {
  url: string;
  width: number;
  height: number;
  sizeBytes: number;
}

/** GET /api/v1/providers/me/profile */
export interface ProfileView {
  accountId: string;
  /** Optimistic-lock version, sent back as If-Match. */
  version: number;
  authType: 'LOCAL' | 'SSO';
  ssoProvider: 'GOOGLE' | 'MICROSOFT' | 'FACEBOOK' | null;
  /** Login identifier. Read-only on this page. */
  email: string;
  companyName: string;
  /** Public name guests see. Not edited on this page. */
  displayName: string;
  /** e.g. "+84" */
  phoneCountryCode: string;
  /** Digits only, e.g. "905123456" */
  phoneNumber: string;
  /** ISO 3166-1 alpha-2. Shard key: changing it can move the account. */
  countryOfResidence: string;
  addressLine: string;
  city: string;
  category: ProviderCategory;
  logo: LogoView | null;
  editableFields: EditableField[];
}

/**
 * PATCH body: any subset of companyName, phoneCountryCode, phoneNumber,
 * countryOfResidence, addressLine, city, category. Email is never sent.
 */
export type ProfilePatchRequest = Partial<
  Pick<
    ProfileView,
    'companyName' | 'phoneCountryCode' | 'phoneNumber' | 'countryOfResidence' | 'addressLine' | 'city' | 'category'
  >
>;

export interface Country {
  code: string;
  name: string;
  dialCode: string;
}

/** Minor units, as in api-contract.md. Shared with other features, so it lives in utils/. */
export type { Money };

/** Read-only data for the "How guests see you" card. [GUESS] endpoint, see README. */
export interface GuestPreviewStats {
  photoUrl: string | null;
  rating: number | null;
  reviewCount: number;
  amenities: string[];
  fromPrice: Money | null;
}

export interface PartnerSharing {
  status: 'ACTIVE' | 'INACTIVE' | 'EXPIRED';
  /** YYYY-MM-DD */
  validFrom: string;
  /** YYYY-MM-DD */
  validUntil: string;
  annualFee: Money;
}

export interface FieldError {
  field: string;
  message: string;
}

/** Normalised error the hooks work with. */
export interface ProfileApiError {
  status: number;
  code: string;
  message: string;
  retryable: boolean;
  fieldErrors: FieldError[];
}

/** One signed-in device on "Password and sign-in" (SRS 2.3). [GUESS] shape, see README. */
export interface SignInSession {
  id: string;
  /** e.g. "MacBook" */
  device: string;
  /** e.g. "Chrome" */
  browser: string;
  /** City guessed from the IP address, e.g. "Da Nang". */
  city: string;
  /** ISO 8601 timestamp of the last request from this device. */
  lastActiveAt: string;
  /** The device making this request. */
  current: boolean;
}

/** GET /api/v1/providers/me/sign-in. [GUESS] endpoint, see README. */
export interface SignInSettings {
  authType: 'LOCAL' | 'SSO';
  ssoProvider: 'GOOGLE' | 'MICROSOFT' | 'FACEBOOK' | null;
  /** Login identifiers, shown as typed by the user. */
  email: string;
  /** E.164 with spaces for display, e.g. "+84 905 123 456"; null when none is set. */
  phone: string | null;
  /** YYYY-MM-DD; null for SSO accounts, which have no local password. */
  passwordChangedAt: string | null;
  googleConnected: boolean;
  /** How long a session lasts on one device. */
  sessionDays: number;
  sessions: SignInSession[];
}
