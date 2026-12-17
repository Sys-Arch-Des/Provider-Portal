// Page test for 2.8 Promotions. It lives at the feature root, not in ui/, because it wires a mock service and
// ui/ may not import services/ (eslint layer rules).
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router';
import { describe, expect, it } from 'vitest';
import { ToastProvider } from '../../components/common/Toast';
import { DiscountServiceProvider } from './services/DiscountServiceContext';
import type { DiscountService } from './services/discountService';
import { createMockDiscountService, type MockDiscountServiceOptions } from './services/discountService.mock';
import { PromotionsOverviewPage } from './ui/PromotionsOverviewPage';
import { formatDate } from './ui/promotionText';

function renderPage(options: MockDiscountServiceOptions = {}, overrides: Partial<DiscountService> = {}) {
  const service = { ...createMockDiscountService({ latencyMs: 0, ...options }), ...overrides };
  render(
    <MemoryRouter>
      <DiscountServiceProvider service={service}>
        <ToastProvider>
          <PromotionsOverviewPage />
        </ToastProvider>
      </DiscountServiceProvider>
    </MemoryRouter>,
  );
  return userEvent.setup();
}

const list = () => screen.getByRole('list', { name: 'Your promotions' });
// A card's name starts with the promotion's name; the End button's name only contains it.
const card = (name: string) => within(list()).getByRole('button', { name: new RegExp(`^${name.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}`) });
/** New promotions and drafts are forms; running and ended ones are regions. */
const editor = (name: string) => screen.queryByRole('form', { name }) ?? screen.getByRole('region', { name });
const notifications = () => screen.getByRole('region', { name: 'Notifications' });

describe('PromotionsOverviewPage', () => {
  it('lists the promotions with their status and opens the draft, as in the design', async () => {
    renderPage();
    await screen.findByRole('list', { name: 'Your promotions' });

    expect(card('10% off every night').textContent).toContain('Running');
    expect(card('10% off every night').textContent).toContain(`Premium members · since ${formatDate('2026-12-01T12:00:00Z')} · 2 room types`);
    expect(card('15% off long stays').textContent).toContain('Premium members · not started');
    expect(card('8% off early season').textContent).toContain(`Ended ${formatDate('2026-11-30T12:00:00Z')}`);
    expect(card('15% off long stays').getAttribute('aria-current')).toBe('true');
    expect(screen.getByRole('form', { name: '15% off long stays' })).toBeTruthy();
  });

  it('shows the empty state, and "New promotion" opens an empty form', async () => {
    const user = renderPage({ empty: true });
    await screen.findByRole('heading', { name: 'No promotions yet' });

    await user.click(screen.getByRole('button', { name: 'New promotion' }));
    const form = editor('New promotion');
    expect(within(form).getByLabelText('Name')).toHaveProperty('value', '');
    expect(document.activeElement).toBe(within(form).getByRole('heading', { name: 'New promotion' }));
  });

  it('checks the form before saving', async () => {
    const user = renderPage({ empty: true });
    await user.click(await screen.findByRole('button', { name: 'New promotion' }));
    const form = editor('New promotion');

    await user.click(within(form).getByRole('button', { name: 'Start promotion' }));
    expect(within(form).getAllByRole('alert').map((a) => a.textContent)).toEqual([
      'Enter a name guests will see, for example "10% off every night".',
      'Enter the discount, for example 10%.',
    ]);
    expect(within(form).getByLabelText('Name').getAttribute('aria-invalid')).toBe('true');
  });

  it('creates and starts a promotion on the rooms switched on, then opens it as running', async () => {
    const user = renderPage({ empty: true });
    await user.click(await screen.findByRole('button', { name: 'New promotion' }));
    const form = editor('New promotion');

    await user.type(within(form).getByLabelText('Name'), 'Early bird');
    await user.type(within(form).getByLabelText('Discount for Premium members'), '12.5');
    await user.click(within(form).getByRole('switch', { name: 'Garden Twin' }));
    expect(within(form).getByText(/with Premium, on Garden Twin/)).toBeTruthy();
    await user.click(within(form).getByRole('button', { name: 'Start promotion' }));

    const running = await screen.findByRole('region', { name: 'Early bird' });
    expect(within(running).getByRole('switch', { name: 'Garden Twin' }).getAttribute('aria-checked')).toBe('true');
    expect(within(running).getByLabelText('Discount for Premium members')).toHaveProperty('value', '12.5%');
    expect(card('Early bird').textContent).toContain('Running');
    expect(notifications().textContent).toContain('“Early bird” is running.');
  });

  it('saves a draft without its rooms and says so', async () => {
    const user = renderPage();
    const form = await screen.findByRole('form', { name: '15% off long stays' });
    expect(within(form).getByText(/A saved draft keeps only its name and discount/)).toBeTruthy();

    const name = within(form).getByLabelText('Name');
    await user.clear(name);
    await user.type(name, '20% off long stays');
    await user.click(within(form).getByRole('button', { name: 'Save as draft' }));

    await waitFor(() => expect(card('20% off long stays').textContent).toContain('Draft'));
    expect(notifications().textContent).toContain('“20% off long stays” is saved as a draft.');
  });

  it('ends a running promotion after the dialog, and keeps it running on "Keep it running"', async () => {
    const user = renderPage();
    await screen.findByRole('list', { name: 'Your promotions' });

    await user.click(screen.getByRole('button', { name: 'End promotion “10% off every night”' }));
    let dialog = screen.getByRole('alertdialog', { name: 'End “10% off every night”?' });
    await user.click(within(dialog).getByRole('button', { name: 'Keep it running' }));
    expect(card('10% off every night').textContent).toContain('Running');

    await user.click(screen.getByRole('button', { name: 'End promotion “10% off every night”' }));
    dialog = screen.getByRole('alertdialog', { name: 'End “10% off every night”?' });
    expect(dialog.textContent).toContain('Stays already booked with it keep the price they paid.');
    await user.click(within(dialog).getByRole('button', { name: 'End promotion' }));

    await waitFor(() => expect(card('10% off every night').textContent).toContain('Ended'));
    expect(screen.queryByRole('button', { name: /End promotion “10% off every night”/ })).toBeNull();
    expect(notifications().textContent).toContain('“10% off every night” has ended.');
  });

  it('switches rooms of a running promotion straight away and names the promotion a room uses now', async () => {
    const user = renderPage();
    await screen.findByRole('list', { name: 'Your promotions' });
    await user.click(card('10% off every night'));
    const running = editor('10% off every night');
    expect(within(running).getByLabelText('Name').hasAttribute('readonly')).toBe(true);

    const garden = within(running).getByRole('switch', { name: 'Garden Twin' });
    expect(garden.getAttribute('aria-checked')).toBe('false');
    await user.click(garden);
    await waitFor(() => expect(within(running).getByRole('switch', { name: 'Garden Twin' }).getAttribute('aria-checked')).toBe('true'));
    await waitFor(() => expect(card('10% off every night').textContent).toContain('3 room types'));

    await user.click(card('15% off long stays'));
    const draft = screen.getByRole('form', { name: '15% off long stays' });
    const deluxe = within(draft).getByRole('switch', { name: 'Deluxe Double' });
    expect(document.getElementById(deluxe.getAttribute('aria-describedby') ?? '')?.textContent).toBe('Uses “10% off every night” now');
  });

  it('shows a failed action as a toast', async () => {
    const user = renderPage({}, {
      startPackage: () => Promise.reject(Object.assign(new Error('x'), { name: 'DiscountError' })),
    });
    const form = await screen.findByRole('form', { name: '15% off long stays' });
    await user.click(within(form).getByRole('button', { name: 'Start promotion' }));
    await waitFor(() => expect(notifications().textContent).toContain('That did not work. Check your connection and try again.'));
  });

  it('keeps the promotions when the rooms cannot be loaded', async () => {
    renderPage({}, { listRooms: () => Promise.reject(new Error('room-service down')) });
    const form = await screen.findByRole('form', { name: '15% off long stays' });
    expect(within(form).getByRole('alert').textContent).toContain('We could not load your rooms');
    expect(within(form).queryByRole('switch')).toBeNull();
  });

  it('offers to try again when the promotions cannot be loaded', async () => {
    renderPage({}, { listPackages: () => Promise.reject(new Error('down')) });
    expect((await screen.findByRole('alert')).textContent).toBe('We could not load your promotions.');
    expect(screen.getByRole('button', { name: 'Try again' })).toBeTruthy();
  });

  it('keeps a start that worked and says which rooms failed, until the provider closes the message', async () => {
    const user = renderPage({}, { assignPackage: () => Promise.reject(new Error('room-service down')) });
    const form = await screen.findByRole('form', { name: '15% off long stays' });
    await user.click(within(form).getByRole('switch', { name: 'Garden Twin' }));
    await user.click(within(form).getByRole('button', { name: 'Start promotion' }));

    await waitFor(() => expect(card('15% off long stays').textContent).toContain('Running'));
    const warning = within(notifications()).getByText('1 room could not be given this promotion. Switch it on again below.');
    expect(within(warning.parentElement!).getByRole('button', { name: 'OK' })).toBeTruthy();
  });

  it('keeps keyboard focus on a room switch while its change is saved', async () => {
    const user = renderPage({ latencyMs: 30 });
    await screen.findByRole('list', { name: 'Your promotions' }, { timeout: 2000 });
    await user.click(card('10% off every night'));
    const garden = within(editor('10% off every night')).getByRole('switch', { name: 'Garden Twin' });
    garden.focus();
    await user.keyboard(' ');

    expect(document.activeElement).toBe(garden);
    expect(garden.getAttribute('aria-disabled')).toBe('true');
    await waitFor(() => expect(garden.getAttribute('aria-checked')).toBe('true'));
    expect(document.activeElement).toBe(garden);
  });

  // jsdom does not move focus off a disabled button, so focus itself cannot be checked here. What keeps focus in a
  // browser is that the button stays enabled and says aria-disabled instead; that is what this test checks.
  it('keeps "Save as draft" enabled (aria-disabled) while saving, so focus stays on it', async () => {
    const user = renderPage({ latencyMs: 30 });
    const form = await screen.findByRole('form', { name: '15% off long stays' }, { timeout: 2000 });
    const save = within(form).getByRole<HTMLButtonElement>('button', { name: 'Save as draft' });
    const start = within(form).getByRole<HTMLButtonElement>('button', { name: 'Start promotion' });
    await user.click(save);

    expect(save.getAttribute('aria-disabled')).toBe('true');
    expect(save.disabled).toBe(false);
    expect(start.getAttribute('aria-disabled')).toBe('true');
    expect(start.disabled).toBe(false);
    await waitFor(() => expect(notifications().textContent).toContain('is saved as a draft'));
    expect(save.getAttribute('aria-disabled')).toBeNull();
  });

  it('creates one promotion when "Start promotion" is pressed twice while saving', async () => {
    const base = createMockDiscountService({ latencyMs: 30 });
    let creates = 0;
    const user = renderPage({}, {
      ...base,
      createPackage: (...args) => {
        creates += 1;
        return base.createPackage(...args);
      },
    });
    await user.click(await screen.findByRole('button', { name: 'New promotion' }, { timeout: 2000 }));
    const form = editor('New promotion');
    await user.type(within(form).getByLabelText('Name'), 'Twice');
    await user.type(within(form).getByLabelText('Discount for Premium members'), '10');
    const start = within(form).getByRole('button', { name: 'Start promotion' });
    await user.click(start);
    await user.click(start);

    await waitFor(() => expect(notifications().textContent).toContain('“Twice” is running.'));
    expect(creates).toBe(1);
  });

  it('saves a draft once when "Save as draft" is pressed twice while saving', async () => {
    const base = createMockDiscountService({ latencyMs: 30 });
    let updates = 0;
    const user = renderPage({}, {
      ...base,
      updateDraft: (...args) => {
        updates += 1;
        return base.updateDraft(...args);
      },
    });
    const form = await screen.findByRole('form', { name: '15% off long stays' }, { timeout: 2000 });
    const save = within(form).getByRole('button', { name: 'Save as draft' });
    await user.click(save);
    await user.click(save);

    await waitFor(() => expect(notifications().textContent).toContain('is saved as a draft'));
    expect(updates).toBe(1);
  });

  it('ends a promotion once when "End promotion" is pressed again while ending', async () => {
    const base = createMockDiscountService({ latencyMs: 30 });
    let ends = 0;
    const user = renderPage({}, {
      ...base,
      endPackage: (...args) => {
        ends += 1;
        return base.endPackage(...args);
      },
    });
    await screen.findByRole('list', { name: 'Your promotions' }, { timeout: 2000 });
    const endButton = screen.getByRole('button', { name: 'End promotion “10% off every night”' });
    await user.click(endButton);
    await user.click(within(screen.getByRole('alertdialog')).getByRole('button', { name: 'End promotion' }));
    expect(endButton.getAttribute('aria-disabled')).toBe('true');
    await user.click(endButton);
    expect(screen.queryByRole('alertdialog')).toBeNull();

    await waitFor(() => expect(card('10% off every night').textContent).toContain('Ended'));
    expect(ends).toBe(1);
  });

  it('refuses a discount above 90 % (D23)', async () => {
    const user = renderPage({ empty: true });
    await user.click(await screen.findByRole('button', { name: 'New promotion' }));
    const form = editor('New promotion');
    await user.type(within(form).getByLabelText('Name'), 'Too much');
    await user.type(within(form).getByLabelText('Discount for Premium members'), '95');
    await user.click(within(form).getByRole('button', { name: 'Start promotion' }));
    expect(within(form).getByRole('alert').textContent).toBe('Use a number above 0 and up to 90, with at most two decimals.');
  });

  it('moves focus to the ended promotion, as its End button goes away', async () => {
    const user = renderPage();
    await screen.findByRole('list', { name: 'Your promotions' });
    await user.click(screen.getByRole('button', { name: 'End promotion “10% off every night”' }));
    await user.click(within(screen.getByRole('alertdialog')).getByRole('button', { name: 'End promotion' }));

    await waitFor(() => expect(card('10% off every night').textContent).toContain('Ended'));
    expect(document.activeElement).toBe(card('10% off every night'));
  });
});
