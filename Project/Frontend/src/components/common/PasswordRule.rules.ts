const rules = [
  { id: 'length', label: 'At least 8 characters', matches: (value: string) => Array.from(value).length >= 8 },
  { id: 'uppercase', label: 'An uppercase letter', matches: (value: string) => /\p{Lu}/u.test(value) },
  { id: 'digit', label: 'A digit', matches: (value: string) => /\p{Nd}/u.test(value) },
  { id: 'special', label: 'A special character', matches: (value: string) => /[\p{P}\p{S}]/u.test(value) },
] as const;

export function getPasswordRules(password: string) {
  return rules.map(({ id, label, matches }) => ({ id, label, met: matches(password) }));
}
