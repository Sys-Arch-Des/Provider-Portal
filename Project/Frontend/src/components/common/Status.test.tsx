import { describe, expect, it } from 'vitest';
import { render, screen } from '@testing-library/react';
import { Status } from './Status';

describe('Status', () => {
  it('renders the label with the tone class', () => {
    render(<Status tone="danger">Cancelled by guest</Status>);
    const status = screen.getByText('Cancelled by guest');
    expect(status.classList.contains('ui-status')).toBe(true);
    expect(status.classList.contains('ui-status--danger')).toBe(true);
  });

  it('hides the dot from assistive technology', () => {
    const { container } = render(<Status tone="ok">Confirmed</Status>);
    expect(container.querySelector('.ui-status__dot')?.getAttribute('aria-hidden')).toBe('true');
  });
});
