import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { useState } from 'react';
import { describe, expect, it } from 'vitest';
import { Switch } from './Switch';

function Labelled({ busy }: { busy?: boolean }) {
  const [on, setOn] = useState(false);
  return (
    <>
      <span id="room">Garden Twin</span>
      <Switch checked={on} onChange={setOn} busy={busy} aria-labelledby="room" />
    </>
  );
}

describe('Switch', () => {
  it('is a named switch that flips on click and with Space', async () => {
    const user = userEvent.setup();
    render(<Labelled />);
    const toggle = screen.getByRole('switch', { name: 'Garden Twin' });
    expect(toggle.getAttribute('aria-checked')).toBe('false');

    await user.click(toggle);
    expect(toggle.getAttribute('aria-checked')).toBe('true');
    await user.keyboard(' ');
    expect(toggle.getAttribute('aria-checked')).toBe('false');
  });

  it('cannot be flipped while busy', async () => {
    const user = userEvent.setup();
    render(<Labelled busy />);
    const toggle = screen.getByRole('switch', { name: 'Garden Twin' });
    expect(toggle.getAttribute('aria-busy')).toBe('true');
    await user.click(toggle);
    expect(toggle.getAttribute('aria-checked')).toBe('false');
  });
});
