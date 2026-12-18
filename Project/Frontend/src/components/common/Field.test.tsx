import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import { Field } from './Field';
import { TextField } from './TextField';

describe('Field', () => {
  it('links the label, guidance and error to the rendered control', () => {
    const { rerender } = render(
      <Field label="Promotion description" id="promotion-description" required
        description="Describe the offer" error="Enter a description">
        {(controlProps) => <textarea {...controlProps} />}
      </Field>,
    );

    const control = screen.getByRole<HTMLTextAreaElement>('textbox', {
      name: 'Promotion description',
      description: 'Describe the offer Enter a description',
    });
    expect(control.id).toBe('promotion-description');
    expect(control.required).toBe(true);
    expect(control.getAttribute('aria-invalid')).toBe('true');
    expect(screen.getByRole('alert').textContent).toBe('Enter a description');

    rerender(
      <Field label="Promotion description" id="promotion-description" required description="Describe the offer">
        {(controlProps) => <textarea {...controlProps} />}
      </Field>,
    );

    expect(screen.queryByRole('alert')).toBeNull();
    expect(control.getAttribute('aria-invalid')).toBeNull();
    expect(screen.getByRole('textbox', {
      name: 'Promotion description',
      description: 'Describe the offer',
    })).toBe(control);
  });

  it('keeps text fields independently labelled and reports changes', async () => {
    const onChange = vi.fn();
    render(
      <>
        <TextField label="Promotion name" onChange={onChange} />
        <TextField label="Promotion code" readOnly value="WEEKEND" />
      </>,
    );

    const name = screen.getByRole<HTMLInputElement>('textbox', { name: 'Promotion name' });
    const code = screen.getByRole<HTMLInputElement>('textbox', { name: 'Promotion code' });
    expect(name.id).not.toBe(code.id);
    expect(code.value).toBe('WEEKEND');
    expect(code.readOnly).toBe(true);

    await userEvent.type(name, 'Weekend rate');
    expect(onChange).toHaveBeenLastCalledWith('Weekend rate');
  });
});
