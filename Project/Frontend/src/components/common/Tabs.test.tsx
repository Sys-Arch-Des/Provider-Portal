import { useState } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { Tabs, type TabItem } from './Tabs';

type Status = 'new' | 'confirmed';
const TABS: TabItem<Status>[] = [
  { value: 'new', label: 'New requests', count: 3 },
  { value: 'confirmed', label: 'Confirmed' },
];

function Demo() {
  const [value, setValue] = useState<Status>('new');
  return (
    <Tabs label="Booking status" tabs={TABS} value={value} onChange={setValue}>
      content for {value}
    </Tabs>
  );
}

describe('Tabs', () => {
  afterEach(() => vi.restoreAllMocks());

  it('renders each label, shows the count only when given', () => {
    render(<Demo />);
    expect(screen.getByRole('tab', { name: 'New requests 3' })).toBeTruthy();
    expect(screen.getByRole('tab', { name: 'Confirmed' })).toBeTruthy();
  });

  it('renders the children in the active panel and follows tab changes', async () => {
    const user = userEvent.setup();
    render(<Demo />);
    expect(screen.getByRole('tabpanel').textContent).toBe('content for new');

    await user.click(screen.getByRole('tab', { name: 'Confirmed' }));
    expect(screen.getByRole('tabpanel').textContent).toBe('content for confirmed');
  });

  it('scrolls the tabs sideways until the selected one is on the screen', async () => {
    const user = userEvent.setup();
    // The row of tabs is 200 px wide; "New requests" is at 0–150 px and "Confirmed" at 170–260 px.
    vi.spyOn(Element.prototype, 'getBoundingClientRect').mockImplementation(function (this: Element) {
      if (this.getAttribute('role') === 'tablist') return new DOMRect(0, 0, 200, 40);
      const scrolled = this.parentElement?.scrollLeft ?? 0;
      return this.textContent === 'Confirmed' ? new DOMRect(170 - scrolled, 0, 90, 40) : new DOMRect(-scrolled, 0, 150, 40);
    });
    render(<Demo />);
    const list = screen.getByRole('tablist');
    expect(list.scrollLeft).toBe(0);

    await user.click(screen.getByRole('tab', { name: 'Confirmed' }));
    expect(list.scrollLeft).toBe(60);

    await user.click(screen.getByRole('tab', { name: 'New requests 3' }));
    expect(list.scrollLeft).toBe(0);
  });
});
