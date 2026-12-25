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

/** "+84 905 123 456" is how people write it (and the Figma example); the API takes digits only. */
export function normalizePhone(phone: string): string {
  return phone.replace(/\s/g, '');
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

  if (!company || company.length > 255) errors.companyName = 'Enter a company name of up to 255 characters.';
  if (!address || address.length > 1000) errors.address = 'Enter an address of up to 1,000 characters.';
  if (!residenceCountries.some(({ value }) => value === details.countryOfResidence)) {
    errors.countryOfResidence = 'Choose your country of residence.';
  }
  if (!isPhone(normalizePhone(details.phone))) {
    errors.phone = 'Start with the country code, then up to 12 digits, like +84 905 123 456.';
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
