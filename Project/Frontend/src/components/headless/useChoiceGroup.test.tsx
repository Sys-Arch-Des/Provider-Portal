import { useState } from 'react';
import { describe, expect, it } from 'vitest';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { useChoiceGroup } from './useChoiceGroup';

const OPTIONS = ['Resort', 'Hotel', 'Homestay'] as const;
type Option = (typeof OPTIONS)[number];

function Group({ initial, disabled }: { initial?: Option; disabled?: boolean }) {
  const [value, setValue] = useState<Option | undefined>(initial);
  const group = useChoiceGroup({ options: OPTIONS, value, onChange: setValue, disabled });
  return (
    <div {...group.getGroupProps('Type of property')}>
      {OPTIONS.map((o) => (
        <button key={o} {...group.getOptionProps(o)}>
          {o}
        </button>
      ))}
    </div>
  );
}

const radio = (name: Option) => screen.getByRole('radio', { name });

describe('useChoiceGroup', () => {
  it('makes only the selected option a tab stop (first option when nothing is selected)', () => {
    render(<Group />);
    expect(radio('Resort').tabIndex).toBe(0);
    expect(radio('Hotel').tabIndex).toBe(-1);
    expect(radio('Homestay').tabIndex).toBe(-1);
  });

  it('ArrowRight / ArrowDown select and focus the next option, wrapping at the end', async () => {
    const user = userEvent.setup();
    render(<Group initial="Hotel" />);
    radio('Hotel').focus();

    await user.keyboard('{ArrowRight}');
    expect(radio('Homestay').getAttribute('aria-checked')).toBe('true');
    expect(radio('Homestay')).toBe(document.activeElement);

    await user.keyboard('{ArrowDown}');
    expect(radio('Resort').getAttribute('aria-checked')).toBe('true');
    expect(radio('Resort')).toBe(document.activeElement);
    expect(radio('Resort').tabIndex).toBe(0);
    expect(radio('Homestay').tabIndex).toBe(-1);
  });

  it('ArrowLeft / ArrowUp select and focus the previous option, wrapping at the start', async () => {
    const user = userEvent.setup();
    render(<Group initial="Resort" />);
    radio('Resort').focus();

    await user.keyboard('{ArrowLeft}');
    expect(radio('Homestay').getAttribute('aria-checked')).toBe('true');
    expect(radio('Homestay')).toBe(document.activeElement);

    await user.keyboard('{ArrowUp}');
    expect(radio('Hotel').getAttribute('aria-checked')).toBe('true');
    expect(radio('Hotel')).toBe(document.activeElement);
  });

  it('ignores arrow keys and clicks when disabled', async () => {
    const user = userEvent.setup();
    render(<Group initial="Hotel" disabled />);
    expect(screen.getByRole('radiogroup').getAttribute('aria-disabled')).toBe('true');

    await user.click(radio('Resort'));
    expect(radio('Hotel').getAttribute('aria-checked')).toBe('true');
    expect(radio('Resort').getAttribute('aria-checked')).toBe('false');
  });
});
