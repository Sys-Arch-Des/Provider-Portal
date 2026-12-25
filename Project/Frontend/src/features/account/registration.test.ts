import { describe, expect, it } from 'vitest';
import { normalizePhone, phoneCountry, validateRegistration, type RegistrationField } from './registration';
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
    ['phone', 'blank', ''],
    ['phone', 'a Vietnamese number one digit short', '091234567'],
    ['phone', 'a Vietnamese number one digit long', '09123456789'],
    ['phone', 'a Vietnamese landline one digit short', '0281234567'],
    ['phone', 'a US number while Vietnam is chosen', '202 555 0123'],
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

  it.each([
    ['VN', '0912 345 678'],
    ['VN', '028 1234 5678'],
    ['US', '(202) 555-0123'],
    ['US', '1 202 555 0123'],
  ])('accepts a local number for %s: %s', (countryOfResidence, phone) => {
    expect(validateRegistration({ ...validForm, countryOfResidence, phone })).toEqual({});
  });

  it('refuses a Vietnamese local number once the United States is chosen', () => {
    const errors = validateRegistration({ ...validForm, countryOfResidence: 'US', phone: '0912 345 678' });

    expect(errors).toEqual({ phone: expect.stringContaining('202 555 0123') });
  });

  it('asks only for the country when a local number is typed before choosing one', () => {
    const errors = validateRegistration({ ...validForm, countryOfResidence: '', phone: '0912 345 678' });

    expect(Object.keys(errors)).toEqual(['countryOfResidence']);
  });
});

describe('normalizePhone', () => {
  it.each([
    ['0912 345 678', 'VN', '+84912345678'],
    ['0912.345.678', 'VN', '+84912345678'],
    ['028 1234 5678', 'VN', '+842812345678'],
    ['(202) 555-0123', 'US', '+12025550123'],
    ['1-202-555-0123', 'US', '+12025550123'],
    [' +84 905 123 456 ', 'VN', '+84905123456'],
    ['+84 905 123 456', 'US', '+84905123456'],
    ['+1 (202) 555-0123', 'VN', '+12025550123'],
  ])('reads %s with country %s as %s', (phone, country, expected) => {
    expect(normalizePhone(phone, country)).toBe(expected);
  });

  it('leaves an incomplete local number without a calling code', () => {
    expect(normalizePhone('0912 345', 'VN')).toBe('0912345');
  });
});

describe('phoneCountry', () => {
  it.each([
    ['0912 345 678', 'VN'],
    ['028 1234 5678', 'VN'],
    ['(202) 555-0123', 'US'],
    ['1 202 555 0123', 'US'],
    ['0912 345', undefined],
    ['+84 912 345 678', undefined],
    ['frontdesk@example.com', undefined],
  ])('reads the country of %s as %s', (phone, country) => {
    expect(phoneCountry(phone)).toBe(country);
  });
});
