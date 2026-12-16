// Money as the API sends it: an integer amount in minor units plus an ISO 4217 currency code.

export interface Money {
  /** Minor units: VND has none, so 1200000 means ₫1,200,000; USD 20000 means $200.00. */
  amount: number;
  currency: string;
}

/** Number of minor-unit digits per currency. VND has none; everything else we use has two. */
export function minorDigitsOf(currency: string): number {
  return currency === 'VND' ? 0 : 2;
}

export function formatMoney(m: Money): string {
  const minorDigits = minorDigitsOf(m.currency);
  return new Intl.NumberFormat('en-US', {
    style: 'currency',
    currency: m.currency,
    currencyDisplay: 'narrowSymbol',
    maximumFractionDigits: minorDigits,
    minimumFractionDigits: 0,
  }).format(m.amount / 10 ** minorDigits);
}
