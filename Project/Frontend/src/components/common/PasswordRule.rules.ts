const rules = [
  { id: 'length', label: '8 characters or more', matches: (value: string) => Array.from(value).length >= 8 },
  { id: 'uppercase', label: 'One capital letter', matches: (value: string) => /\p{Lu}/u.test(value) },
  { id: 'digit', label: 'One number', matches: (value: string) => /\p{Nd}/u.test(value) },
  { id: 'special', label: 'One symbol, like ! or #', matches: (value: string) => /[\p{P}\p{S}]/u.test(value) },
] as const;

export function getPasswordRules(password: string) {
  return rules.map(({ id, label, matches }) => ({ id, label, met: matches(password) }));
}
