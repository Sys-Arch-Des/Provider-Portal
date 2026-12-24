import { act, renderHook } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { formatPercent, parsePercent, usePromotionForm } from './usePromotionForm';

describe('parsePercent', () => {
  it.each([
    ['15', 15],
    ['15%', 15],
    [' 12.5 % ', 12.5],
    ['0.01', 0.01],
    ['90', 90],
    ['89.99%', 89.99],
  ])('reads %j as %d', (text, value) => {
    expect(parsePercent(text)).toBe(value);
  });

  it.each(['', '0', '0%', '90.01', '100', '101', '12.345', '-5', '1e2', 'ten', '12,5'])('refuses %j', (text) => {
    expect(parsePercent(text)).toBeNull();
  });
});

describe('usePromotionForm', () => {
  it('starts from the draft and shows the percent with its sign', () => {
    const { result } = renderHook(() => usePromotionForm({ name: '15% off long stays', discountPercent: 15, roomIds: ['r-1'] }));
    expect(result.current.percentText).toBe(formatPercent(15));
    expect([...result.current.roomIds]).toEqual(['r-1']);
  });

  it('shows no errors until the first save, then returns null', () => {
    const { result } = renderHook(() => usePromotionForm({ name: '', discountPercent: null, roomIds: [] }));
    expect(result.current.nameError).toBeNull();
    expect(result.current.percentError).toBeNull();

    let input: unknown;
    act(() => {
      input = result.current.validate();
    });
    expect(input).toBeNull();
    expect(result.current.nameError).toMatch(/Enter a name/);
    expect(result.current.percentError).toMatch(/Enter the discount/);

    act(() => result.current.setPercentText('150'));
    expect(result.current.percentError).toMatch(/above 0 and up to 90/);
  });

  it('trims the name and parses the percent for the request body', () => {
    const { result } = renderHook(() => usePromotionForm({ name: '', discountPercent: null, roomIds: [] }));
    act(() => {
      result.current.setName('  Early bird  ');
      result.current.setPercentText('12.5%');
    });
    let input: unknown;
    act(() => {
      input = result.current.validate();
    });
    expect(input).toEqual({ name: 'Early bird', discountPercent: 12.5 });
  });

  it('switches rooms on and off', () => {
    const { result } = renderHook(() => usePromotionForm({ name: 'x', discountPercent: 5, roomIds: [] }));
    act(() => result.current.toggleRoom('r-1', true));
    act(() => result.current.toggleRoom('r-2', true));
    act(() => result.current.toggleRoom('r-1', false));
    expect([...result.current.roomIds]).toEqual(['r-2']);
  });
});
