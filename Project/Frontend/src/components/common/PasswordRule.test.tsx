import { render, screen, within } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { PasswordRule } from './PasswordRule';
import { TextField } from './TextField';

describe('PasswordRule', () => {
  it('associates the checklist with the password input and updates the rule states', () => {
    const { rerender } = render(
      <TextField label="Password" type="password" description={<PasswordRule password="Ab1!" />} />,
    );
    const input = screen.getByLabelText('Password');
    const list = screen.getByRole('list', { name: 'Password requirements' });
    const rules = within(list).getAllByRole('listitem');
    expect(document.getElementById(input.getAttribute('aria-describedby')!)?.contains(list)).toBe(true);
    expect(rules.map((rule) => rule.textContent)).toEqual([
      expect.stringContaining('At least 8 characters (not met)'),
      expect.stringContaining('An uppercase letter (met)'),
      expect.stringContaining('A digit (met)'),
      expect.stringContaining('A special character (met)'),
    ]);

    rerender(<TextField label="Password" type="password" description={<PasswordRule password="Signal12 " />} />);
    expect(rules[0].textContent).toContain('At least 8 characters (met)');
    expect(rules[3].textContent).toContain('A special character (not met)');

    rerender(<TextField label="Password" type="password" description={<PasswordRule password="Signal12!" />} />);
    expect(rules.every((rule) => rule.textContent?.endsWith(' (met)'))).toBe(true);
  });
});
