import { useState } from 'react';
import { describe, expect, it } from 'vitest';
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
});
