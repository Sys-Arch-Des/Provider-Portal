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

/**
 * A typed amount ("1,200,000" or "85.50") as minor units of a currency with `minorDigits` digits. Null when it is not
 * an amount above 0 or has more decimals than the currency has. Works on the digits, so no floating-point rounding.
 */
export function parseMinorUnits(text: string, minorDigits: number): number | null {
  const match = /^(\d+)(?:\.(\d+))?$/.exec(text.replace(/[,\s]/g, ''));
  if (!match || (match[2] ?? '').length > minorDigits) return null;
  const minor = Number(match[1] + (match[2] ?? '').padEnd(minorDigits, '0'));
  return minor > 0 && Number.isSafeInteger(minor) ? minor : null;
}

/** The amount as text for an input, the reverse of parseMinorUnits: "1200000" for VND, "85.50" for USD. */
export function toAmountText({ amount, currency }: Money): string {
  const digits = minorDigitsOf(currency);
  if (digits === 0) return String(amount);
  const text = String(amount).padStart(digits + 1, '0');
  return `${text.slice(0, -digits)}.${text.slice(-digits)}`;
}

/** "$85" for a whole amount, "$85.50" (never "$85.5") otherwise; "₫1,200,000" for VND. */
export function formatMoney(m: Money): string {
  const minorDigits = minorDigitsOf(m.currency);
  const whole = m.amount % 10 ** minorDigits === 0;
  return new Intl.NumberFormat('en-US', {
    style: 'currency',
    currency: m.currency,
    currencyDisplay: 'narrowSymbol',
    maximumFractionDigits: minorDigits,
    minimumFractionDigits: whole ? 0 : minorDigits,
  }).format(m.amount / 10 ** minorDigits);
}
