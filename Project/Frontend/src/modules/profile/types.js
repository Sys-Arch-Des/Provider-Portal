// Shapes and constants for the Provider profile feature (SRS 2.3).
// Shapes follow design/profile-rooms/profile-rooms-design.md §4.3 (ProfileView,
// ProfilePatchRequest, LogoView). Enum values follow api-contract.md §1.
// The @typedef blocks are documentation only (editors show them on hover).

/** @typedef {'RESORT' | 'HOTEL' | 'MOTEL_HOSTEL' | 'HOMESTAY'} ProviderCategory */

export const PROVIDER_CATEGORIES = [
  { value: 'RESORT', label: 'Resort' },
  { value: 'HOTEL', label: 'Hotel' },
  { value: 'MOTEL_HOSTEL', label: 'Motel or hostel' },
  { value: 'HOMESTAY', label: 'Homestay' },
];

/**
 * Fields the backend may let the caller edit (allowed-edit matrix, design §5.3).
 * @typedef {'companyName' | 'phone' | 'countryOfResidence' | 'addressLine' | 'city' | 'category'} EditableField
 */

/**
 * @typedef {object} LogoView
 * @property {string} url
 * @property {number} width
 * @property {number} height
 * @property {number} sizeBytes
 */

/**
 * GET /api/v1/providers/me/profile
 * @typedef {object} ProfileView
 * @property {string} accountId
 * @property {number} version            Optimistic-lock version, sent back as If-Match.
 * @property {'LOCAL' | 'SSO'} authType
 * @property {'GOOGLE' | 'MICROSOFT' | 'FACEBOOK' | null} ssoProvider
 * @property {string} email              Login identifier. Read-only on this page.
 * @property {string} companyName
 * @property {string} displayName        Public name guests see. Not edited on this page.
 * @property {string} phoneCountryCode   e.g. "+84"
 * @property {string} phoneNumber        digits only, e.g. "905123456"
 * @property {string} countryOfResidence ISO 3166-1 alpha-2. Shard key: changing it can move the account.
 * @property {string} addressLine
 * @property {string} city
 * @property {ProviderCategory} category
 * @property {LogoView | null} logo
 * @property {EditableField[]} editableFields
 */

/**
 * PATCH body: any subset of companyName, phoneCountryCode, phoneNumber,
 * countryOfResidence, addressLine, city, category. Email is never sent.
 * @typedef {Partial<Pick<ProfileView, 'companyName' | 'phoneCountryCode' | 'phoneNumber' | 'countryOfResidence' | 'addressLine' | 'city' | 'category'>>} ProfilePatchRequest
 */

/** @typedef {{ code: string, name: string, dialCode: string }} Country */

/** Minor units, as in api-contract.md. VND has no minor unit. @typedef {{ amount: number, currency: string }} Money */

/**
 * Read-only data for the "How guests see you" card. [GUESS] endpoint, see README.
 * @typedef {object} GuestPreviewStats
 * @property {string | null} photoUrl
 * @property {number | null} rating
 * @property {number} reviewCount
 * @property {string[]} amenities
 * @property {Money | null} fromPrice
 */

/**
 * @typedef {object} PartnerSharing
 * @property {'ACTIVE' | 'INACTIVE' | 'EXPIRED'} status
 * @property {string} validFrom  YYYY-MM-DD
 * @property {string} validUntil YYYY-MM-DD
 * @property {Money} annualFee
 */

/**
 * Normalised error the hooks work with.
 * @typedef {object} ProfileApiError
 * @property {number} status
 * @property {string} code
 * @property {string} message
 * @property {boolean} retryable
 * @property {{ field: string, message: string }[]} fieldErrors
 */
