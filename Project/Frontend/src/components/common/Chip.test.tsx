import { MemoryRouter } from 'react-router';
import { describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { Chip } from './Chip';

describe('Chip', () => {
  it('is a toggle button that reports the next state', async () => {
    const onToggle = vi.fn();
    render(<Chip selected onToggle={onToggle}>Kitchen</Chip>);
    const chip = screen.getByRole('button', { name: 'Kitchen', pressed: true });

    await userEvent.click(chip);
    expect(onToggle).toHaveBeenCalledWith(false);
  });

  it('is a link that says its state when given a target', () => {
    render(<Chip to="/somewhere" selected>Kitchen</Chip>, { wrapper: MemoryRouter });
    expect(screen.getByRole('link', { name: 'Kitchen (on)' }).getAttribute('href')).toBe('/somewhere');
  });

  it('is a read-only label that says its state when given neither', () => {
    render(<Chip>Kitchen</Chip>);
    expect(screen.getByText('Kitchen').textContent).toBe('Kitchen (off)');
    expect(screen.queryByRole('link')).toBeNull();
    expect(screen.queryByRole('button')).toBeNull();
  });
});
