import { describe, expect, it } from 'vitest';
import { formatMoney, parseMinorUnits } from './money';

describe('parseMinorUnits', () => {
  it.each([
    ['1,200,000', 0, 1_200_000],
    ['1200000', 0, 1_200_000],
    ['85', 2, 8_500],
    ['85.5', 2, 8_550],
    ['85.50', 2, 8_550],
    [' 1,250.99 ', 2, 125_099],
  ])('reads %s with %i decimals as %i', (text, digits, minor) => {
    expect(parseMinorUnits(text, digits)).toBe(minor);
  });

  it.each([
    ['', 0], ['0', 0], ['0.00', 2], ['-5', 0], ['abc', 0], ['12.5', 0], ['12.345', 2], ['1.2.3', 2],
  ])('rejects %s with %i decimals', (text, digits) => {
    expect(parseMinorUnits(text, digits)).toBeNull();
  });
});

describe('formatMoney', () => {
  it.each([
    [1_200_000, 'VND', '₫1,200,000'],
    [8_500, 'USD', '$85'],
    [8_550, 'USD', '$85.50'],
    [8_505, 'USD', '$85.05'],
  ])('shows %i %s as %s', (amount, currency, text) => {
    expect(formatMoney({ amount, currency })).toBe(text);
  });
});
