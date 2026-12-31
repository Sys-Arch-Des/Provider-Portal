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
    const list = screen.getByRole('list');
    const rules = within(list).getAllByRole('listitem');
    expect(document.getElementById(input.getAttribute('aria-describedby')!)?.contains(list)).toBe(true);
    // Chrome reads an aria-label in a description instead of the text under it.
    expect(list.closest('[aria-label]')).toBeNull();
    expect(rules.map((rule) => rule.textContent)).toEqual([
      expect.stringContaining('8 characters or more (not met)'),
      expect.stringContaining('One capital letter (met)'),
      expect.stringContaining('One number (met)'),
      expect.stringContaining('One symbol, like ! or # (met)'),
    ]);

    rerender(<TextField label="Password" type="password" description={<PasswordRule password="Signal12 " />} />);
    expect(rules[0].textContent).toContain('8 characters or more (met)');
    expect(rules[3].textContent).toContain('One symbol, like ! or # (not met)');

    rerender(<TextField label="Password" type="password" description={<PasswordRule password="Signal12!" />} />);
    expect(rules.every((rule) => rule.textContent?.endsWith(' (met)'))).toBe(true);
  });
});
