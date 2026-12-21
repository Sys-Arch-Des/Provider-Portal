import { getPasswordRules } from '../../components/common/PasswordRule.rules';

export const emptyRegistration = {
  companyName: '',
  address: '',
  countryOfResidence: '',
  email: '',
  phone: '',
  password: '',
  confirmPassword: '',
};

export type RegistrationForm = typeof emptyRegistration;
export type RegistrationField = keyof RegistrationForm;
export type RegistrationErrors = Partial<Record<RegistrationField, string>>;

export const residenceCountries = [
  { value: 'VN', label: 'Vietnam' },
  { value: 'AU', label: 'Australia' },
];

export function validateRegistration(form: RegistrationForm): RegistrationErrors {
  const errors: RegistrationErrors = {};
  const company = form.companyName.trim();
  const address = form.address.trim();
  const email = form.email.trim();
  const phone = form.phone.trim();

  if (!company || company.length > 255) errors.companyName = 'Enter a company name of up to 255 characters.';
  if (!address || address.length > 1000) errors.address = 'Enter an address of up to 1,000 characters.';
  if (!residenceCountries.some(({ value }) => value === form.countryOfResidence)) {
    errors.countryOfResidence = 'Choose your country of residence.';
  }
  if (email.length > 254 || !/^[a-z0-9_-]+@[a-z0-9_-]+(?:\.[a-z0-9_-]+)+$/i.test(email)) {
    errors.email = 'Enter a valid email address.';
  }
  if (!/^\+[1-9][0-9]{1,14}$/.test(phone)) {
    errors.phone = 'Enter a phone number in international format, including the calling code.';
  }
  if (form.password.length > 256 || getPasswordRules(form.password).some(({ met }) => !met)) {
    errors.password = 'Meet the password requirements.';
  }
  if (!form.confirmPassword || form.confirmPassword !== form.password) {
    errors.confirmPassword = 'Enter the same password again.';
  }
  return errors;
}

export function isRegistrationField(field: string): field is RegistrationField {
  return Object.hasOwn(emptyRegistration, field);
}
