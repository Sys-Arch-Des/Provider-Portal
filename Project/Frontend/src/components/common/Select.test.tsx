import { describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { Select } from './Select';
import { SelectField } from './SelectField';

const OPTIONS = [
  { value: 'da-nang', label: 'Da Nang' },
  { value: 'hanoi', label: 'Hanoi' },
] as const;

describe('Select', () => {
  it('shows the placeholder until an option is picked, then reports the picked value', async () => {
    const onChange = vi.fn();
    render(<Select aria-label="City" options={OPTIONS} value="" onChange={onChange} placeholder="Choose a city" />);
    const select = screen.getByRole<HTMLSelectElement>('combobox', { name: 'City' });
    expect(select.selectedOptions[0].textContent).toBe('Choose a city');

    await userEvent.selectOptions(select, 'Hanoi');
    expect(onChange).toHaveBeenCalledWith('hanoi');
  });

  it('keeps its label and error when used through SelectField', () => {
    render(<SelectField label="City" options={OPTIONS} value="hanoi" error="Pick another city" />);
    const select = screen.getByRole<HTMLSelectElement>('combobox', { name: 'City' });
    expect(select.value).toBe('hanoi');
    expect(select.getAttribute('aria-invalid')).toBe('true');
    expect(document.getElementById(select.getAttribute('aria-describedby')!)?.textContent).toBe('Pick another city');
  });
});
