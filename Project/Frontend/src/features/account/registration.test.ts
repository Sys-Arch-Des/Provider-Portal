import { describe, expect, it } from 'vitest';
import { normalizePhone, validateRegistration, type RegistrationField } from './registration';
import { validForm } from './testing';

describe('validateRegistration', () => {
  it('accepts a complete form', () => {
    expect(validateRegistration(validForm)).toEqual({});
  });

  it.each<[RegistrationField, string, string]>([
    ['companyName', 'blank', '   '],
    ['companyName', '256 characters', 'a'.repeat(256)],
    ['address', 'blank', ''],
    ['address', '1,001 characters', 'a'.repeat(1001)],
    ['countryOfResidence', 'not chosen', ''],
    ['countryOfResidence', 'not in the list', 'AU'],
    ['email', 'no @', 'frontdesk.example.com'],
    ['email', 'no dot in the domain', 'frontdesk@example'],
    ['email', 'a dot in the local part, which the API refuses', 'front.desk@example.com'],
    ['email', '255 characters', `${'a'.repeat(243)}@example.com`],
    ['phone', 'no calling code', '0912345678'],
    ['phone', 'letters', '+84abc'],
    ['phone', 'only a calling code', '+84'],
    ['phone', '13 digits after a two-digit code', '+841234567890123'],
    ['phone', '13 digits after a one-digit code', '+11234567890123'],
    ['password', '7 characters', 'Room26!'],
    ['password', 'no uppercase letter', 'room2026!'],
    ['password', 'no digit', 'RoomRoom!'],
    ['password', 'no special character', 'Room2026'],
    ['password', '257 characters', `R1!${'a'.repeat(254)}`],
  ])('refuses %s: %s', (field, _reason, value) => {
    const form = { ...validForm, [field]: value };
    if (field === 'password') form.confirmPassword = value;

    expect(Object.keys(validateRegistration(form))).toEqual([field]);
  });

  it.each([['empty', ''], ['different', 'Room2026?']])('refuses a repeated password that is %s', (_reason, value) => {
    expect(Object.keys(validateRegistration({ ...validForm, confirmPassword: value }))).toEqual(['confirmPassword']);
  });

  it.each(['+84 905 123 456', '+1 202 555 0123', '+84123456789012', '+353 1 234 5678'])('accepts the phone number %s', (phone) => {
    expect(validateRegistration({ ...validForm, phone })).toEqual({});
  });

  it.each(['VN', 'US'])('accepts the country of residence %s', (countryOfResidence) => {
    expect(validateRegistration({ ...validForm, countryOfResidence })).toEqual({});
  });

  it('removes spaces from a phone number', () => {
    expect(normalizePhone(' +84 905 123 456 ')).toBe('+84905123456');
  });
});
