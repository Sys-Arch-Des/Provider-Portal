import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { FormEvent } from 'react';
import { describe, expect, it, vi } from 'vitest';
import { Button } from './Button';

describe('Button', () => {
  it('only submits a form when given the submit type', async () => {
    const onSubmit = vi.fn((event: FormEvent<HTMLFormElement>) => event.preventDefault());
    render(
      <form onSubmit={onSubmit}>
        <Button type={undefined}>Preview</Button>
        <Button type="submit">Save draft</Button>
      </form>,
    );

    await userEvent.click(screen.getByRole('button', { name: 'Preview' }));
    expect(onSubmit).not.toHaveBeenCalled();

    await userEvent.click(screen.getByRole('button', { name: 'Save draft' }));
    expect(onSubmit).toHaveBeenCalledOnce();
  });

  it('prevents activation and exposes its busy state while saving', async () => {
    const onClick = vi.fn();
    const { rerender } = render(<Button busy onClick={onClick}>Save draft</Button>);
    const button = screen.getByRole<HTMLButtonElement>('button', { name: 'Save draft' });

    expect(button.disabled).toBe(true);
    expect(button.getAttribute('aria-busy')).toBe('true');
    await userEvent.click(button);
    expect(onClick).not.toHaveBeenCalled();

    rerender(<Button onClick={onClick}>Save draft</Button>);
    expect(button.getAttribute('aria-busy')).toBeNull();
    await userEvent.click(button);
    expect(onClick).toHaveBeenCalledOnce();
  });
});
