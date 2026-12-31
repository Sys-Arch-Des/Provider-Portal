import { getPasswordRules } from '../../components/common/PasswordRule.rules';

/** What every provider fills in. With Google that is all: the email comes from Google and there is no password. */
export const emptyDetails = {
  companyName: '',
  address: '',
  countryOfResidence: '',
  phone: '',
};

export const emptyRegistration = {
  ...emptyDetails,
  email: '',
  password: '',
  confirmPassword: '',
};

export type BusinessDetails = typeof emptyDetails;
export type DetailErrors = Partial<Record<keyof BusinessDetails, string>>;
export type RegistrationForm = typeof emptyRegistration;
export type RegistrationField = keyof RegistrationForm;
export type RegistrationErrors = Partial<Record<RegistrationField, string>>;

export const residenceCountries = [
  { value: 'VN', label: 'Vietnam' },
  { value: 'US', label: 'United States' },
];

// Calling codes of one or two digits; every other code has three. The server checks that the code exists.
const CALLING_CODE = /^\+(1|7|2[07]|3[0-469]|4[013-9]|5[1-8]|6[0-6]|8[1246]|9[0-58]|[2-9]\d{2})/;

// How people write a full number inside each residence country, and how to turn it into an international one.
const LOCAL_PHONES: Record<string, { pattern: RegExp; callingCode: string; example: string }> = {
  // 0 and 9 digits, or 02 and 9 digits for a landline.
  VN: { pattern: /^0([3-9]\d{8}|2\d{9})$/, callingCode: '+84', example: '0905 123 456' },
  // 10 digits, with or without a 1 in front.
  US: { pattern: /^1?([2-9]\d{2}[2-9]\d{6})$/, callingCode: '+1', example: '202 555 0123' },
};

function withoutSeparators(phone: string): string {
  return phone.replace(/[\s().-]/g, '');
}

/**
 * The country whose local form the number has, for when none is chosen: with 0 in front it is Vietnamese, 10 digits
 * without it are from the US. This holds only for VN and US. Another country may share a form, so check before adding one.
 */
export function phoneCountry(phone: string): string | undefined {
  const digits = withoutSeparators(phone);
  return Object.keys(LOCAL_PHONES).find((country) => LOCAL_PHONES[country].pattern.test(digits));
}

/**
 * The number as the API takes it: "+", the calling code and digits. A complete local number gets the calling code of
 * the country of residence ("0905 123 456" in Vietnam becomes "+84905123456"). A number typed with "+" keeps its own
 * code, whatever the country. Anything else only loses its separators, and validation refuses it.
 */
export function normalizePhone(phone: string, country: string): string {
  const digits = withoutSeparators(phone);
  const local = LOCAL_PHONES[country];
  const national = local?.pattern.exec(digits)?.[1];
  return national ? local.callingCode + national : digits;
}

/** International number: a calling code, then 1 to 12 digits (PP-REG-M03). */
function isPhone(phone: string): boolean {
  const code = CALLING_CODE.exec(phone)?.[0];
  return code !== undefined && /^\d{1,12}$/.test(phone.slice(code.length));
}

export function validateDetails(details: BusinessDetails): DetailErrors {
  const errors: DetailErrors = {};
  const company = details.companyName.trim();
  const address = details.address.trim();
  const phone = normalizePhone(details.phone, details.countryOfResidence);

  if (!company || company.length > 255) errors.companyName = 'Enter a company name of up to 255 characters.';
  if (!address || address.length > 1000) errors.address = 'Enter an address of up to 1,000 characters.';
  if (!residenceCountries.some(({ value }) => value === details.countryOfResidence)) {
    errors.countryOfResidence = 'Choose your country of residence.';
  }
  const localPhone = LOCAL_PHONES[details.countryOfResidence];
  // Before a country is chosen, a local number of any of them may still be right; the country error is enough.
  const awaitsCountry = !localPhone && phoneCountry(phone) !== undefined;
  if (!isPhone(phone) && !awaitsCountry) {
    errors.phone = localPhone && !phone.startsWith('+')
      ? `Enter the full number, like ${localPhone.example}, or start with the country code, like +84.`
      : 'Start with the country code, then up to 12 digits, like +84 905 123 456.';
  }
  return errors;
}

export function validateRegistration(form: RegistrationForm): RegistrationErrors {
  const errors: RegistrationErrors = validateDetails(form);
  const email = form.email.trim();

  if (email.length > 254 || !/^[a-z0-9_-]+@[a-z0-9_-]+(?:\.[a-z0-9_-]+)+$/i.test(email)) {
    errors.email = 'Enter a valid email address.';
  }
  if (form.password.length > 256 || getPasswordRules(form.password).some(({ met }) => !met)) {
    errors.password = 'Meet the password requirements.';
  }
  if (!form.confirmPassword) errors.confirmPassword = 'Repeat the password.';
  else if (form.confirmPassword !== form.password) errors.confirmPassword = 'The two passwords don’t match.';
  return errors;
}

export function isDetailField(field: string): field is keyof BusinessDetails {
  return Object.hasOwn(emptyDetails, field);
}

export function isRegistrationField(field: string): field is RegistrationField {
  return Object.hasOwn(emptyRegistration, field);
}
