import { describe, expect, it } from 'vitest';
import { checkStay, defaultStay, localToday, readFilters, readStay, toParams, withGuests } from './criteria';
import type { Stay } from './types';

const TODAY = '2026-12-24';
const stay: Stay = { city: 'da-nang', checkIn: '2027-01-18', checkOut: '2027-01-21', adults: 3, children: 1, rooms: 2, q: '' };

describe('checkStay', () => {
  it.each([
    ['a normal stay', {}, {}],
    ['check-in today', { checkIn: TODAY, checkOut: '2026-12-25' }, {}],
    ['exactly 30 nights', { checkOut: '2027-02-17' }, {}],
    ['31 nights', { checkOut: '2027-02-18' }, { dates: 'A stay can be 30 nights at most.' }],
    ['check-in yesterday', { checkIn: '2026-12-23', checkOut: '2026-12-25' }, { dates: 'Check-in can’t be in the past.' }],
    ['no nights', { checkOut: '2027-01-18' }, { dates: 'Check-out must be after check-in.' }],
    ['a missing date', { checkOut: '' }, { dates: 'Choose both dates.' }],
    ['a date that does not exist', { checkOut: '2027-02-30' }, { dates: 'Choose both dates.' }],
    ['no city', { city: '' }, { city: 'Choose a place.' }],
  ])('%s', (_name, change, errors) => {
    expect(checkStay({ ...stay, ...change }, TODAY)).toEqual(errors);
  });

  it('accepts the default dates once a place is chosen', () => {
    expect(checkStay({ ...defaultStay('2026-12-28'), city: 'da-nang' }, '2026-12-28')).toEqual({});
    expect(defaultStay('2026-12-28')).toMatchObject({ checkIn: '2027-01-04', checkOut: '2027-01-05' });
  });
});

it('keeps the rooms within the number of guests', () => {
  expect(withGuests({ ...stay, rooms: 4 }, { adults: 1 })).toMatchObject({ adults: 1, children: 1, rooms: 2 });
  expect(withGuests(stay, { adults: 0 }).adults).toBe(1);
});

it('uses the local calendar day as today', () => {
  expect(localToday(new Date(2026, 11, 5, 0, 30))).toBe('2026-12-05');
});

describe('the search in the URL', () => {
  const codes = ['FREE_WIFI', 'KITCHEN'];

  it('reads back what it wrote', () => {
    const params = toParams(stay, { categories: ['HOTEL', 'HOMESTAY'], amenities: ['KITCHEN'] });

    expect(readStay(params)).toEqual(stay);
    expect(readFilters(params, codes)).toEqual({ categories: ['HOTEL', 'HOMESTAY'], amenities: ['KITCHEN'] });
  });

  it('has no stay before the first search', () => {
    expect(readStay(new URLSearchParams('category=HOTEL'))).toBeNull();
  });

  it('keeps the keyword without spaces around it, and leaves an empty one out of the URL', () => {
    expect(readStay(toParams({ ...stay, q: 'lotus & co' }, { categories: [], amenities: [] }))?.q).toBe('lotus & co');
    expect(readStay(new URLSearchParams('city=da-nang&q=%20lotus%20'))?.q).toBe('lotus');
    expect(readStay(new URLSearchParams(`city=da-nang&q=${'a'.repeat(200)}`))?.q).toHaveLength(100);
    expect(toParams(stay, { categories: [], amenities: [] }).has('q')).toBe(false);
  });

  it('reads a date that does not exist as no date', () => {
    expect(readStay(new URLSearchParams('city=da-nang&checkIn=abc&checkOut=2027-02-30'))).toMatchObject({ checkIn: '', checkOut: '' });
  });

  it('repairs guest numbers and drops filters it does not know', () => {
    const params = new URLSearchParams('city=da-nang&adults=0&children=x&rooms=99&category=CASTLE&amenity=POOL&amenity=FREE_WIFI');

    expect(readStay(params)).toMatchObject({ adults: 1, children: 0, rooms: 1 });
    expect(readFilters(params, codes)).toEqual({ categories: [], amenities: ['FREE_WIFI'] });
  });
});
