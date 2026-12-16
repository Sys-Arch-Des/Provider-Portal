import { useState } from 'react';
import { describe, expect, it } from 'vitest';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { useTabs } from './useTabs';

const TABS = ['new', 'confirmed', 'archived'] as const;
type Tab = (typeof TABS)[number];

function Demo({ initial = 'new' }: { initial?: Tab }) {
  const [value, setValue] = useState<Tab>(initial);
  const tabs = useTabs({ tabs: TABS, value, onChange: setValue });
  return (
    <div>
      <div {...tabs.getTabListProps('Booking status')}>
        {TABS.map((t) => (
          <button key={t} {...tabs.getTabProps(t)}>
            {t}
          </button>
        ))}
      </div>
      {TABS.map((t) => (
        <div key={t} {...tabs.getPanelProps(t)}>
          {t} panel
        </div>
      ))}
    </div>
  );
}

const tab = (name: Tab) => screen.getByRole('tab', { name });

describe('useTabs', () => {
  it('exposes tablist, tabs and the active panel with linked ids', () => {
    render(<Demo initial="confirmed" />);
    expect(screen.getByRole('tablist', { name: 'Booking status' })).toBeTruthy();
    expect(tab('confirmed').getAttribute('aria-selected')).toBe('true');
    expect(tab('new').getAttribute('aria-selected')).toBe('false');

    const panel = screen.getByRole('tabpanel');
    expect(panel.textContent).toBe('confirmed panel');
    expect(tab('confirmed').getAttribute('aria-controls')).toBe(panel.id);
    expect(panel.getAttribute('aria-labelledby')).toBe(tab('confirmed').id);
  });

  it('makes only the active tab tabbable', () => {
    render(<Demo initial="confirmed" />);
    expect(tab('confirmed').tabIndex).toBe(0);
    expect(tab('new').tabIndex).toBe(-1);
    expect(tab('archived').tabIndex).toBe(-1);
  });

  it('clicking a tab selects it and shows its panel', async () => {
    const user = userEvent.setup();
    render(<Demo />);
    await user.click(tab('archived'));
    expect(tab('archived').getAttribute('aria-selected')).toBe('true');
    expect(screen.getByRole('tabpanel').textContent).toBe('archived panel');
  });

  it('ArrowRight / ArrowLeft move focus and selection, wrapping at both ends', async () => {
    const user = userEvent.setup();
    render(<Demo initial="archived" />);
    tab('archived').focus();

    await user.keyboard('{ArrowRight}');
    expect(tab('new').getAttribute('aria-selected')).toBe('true');
    expect(tab('new')).toBe(document.activeElement);

    await user.keyboard('{ArrowLeft}');
    expect(tab('archived').getAttribute('aria-selected')).toBe('true');
    expect(tab('archived')).toBe(document.activeElement);
  });

  it('Home and End jump to the first and last tab', async () => {
    const user = userEvent.setup();
    render(<Demo initial="confirmed" />);
    tab('confirmed').focus();

    await user.keyboard('{End}');
    expect(tab('archived').getAttribute('aria-selected')).toBe('true');
    expect(tab('archived')).toBe(document.activeElement);

    await user.keyboard('{Home}');
    expect(tab('new').getAttribute('aria-selected')).toBe('true');
    expect(tab('new')).toBe(document.activeElement);
  });
});
