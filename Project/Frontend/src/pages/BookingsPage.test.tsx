import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, describe, expect, it } from 'vitest';
import { BookingServiceProvider, createMockBookingService, type BookingService } from '../features/bookings';
import { bookingFilterStore } from '../stores/bookingFilterStore';
import { BookingsOverviewPage } from '../features/bookings/ui/BookingsOverviewPage';

const NOW = new Date('2027-01-08T09:00:00Z');

function renderPage(service: BookingService = createMockBookingService(0, () => NOW)) {
  render(
    <BookingServiceProvider service={service}>
      <BookingsOverviewPage now={NOW} />
    </BookingServiceProvider>,
  );
}

beforeEach(() => {
  bookingFilterStore.setTab('new');
  bookingFilterStore.setBranch('all');
});

describe('Bookings page', () => {
  it('opens on New requests: the five tabs with counts, the newest request first and what the guests paid', async () => {
    renderPage();

    expect(await screen.findByRole('tab', { name: 'New requests 6' })).toBeTruthy();
    for (const name of ['Confirmed 3', 'Cancelled 2', 'Checked out 2', 'Archived 1']) {
      expect(screen.getByRole('tab', { name })).toBeTruthy();
    }
    expect(screen.getByText(/6 new requests are waiting for you\. Guests have already paid/)).toBeTruthy();
    expect(screen.getByText('₫21,090,000').tagName).toBe('STRONG');
    const rows = screen.getAllByRole('listitem');
    expect(rows).toHaveLength(6);
    expect(within(rows[0]).getByText('Nguyen Thi Mai')).toBeTruthy();
    expect(within(rows[0]).getByText('2 × Deluxe Double · 3 adults, 1 child')).toBeTruthy();
    expect(within(rows[0]).getByText('Riverside, Da Nang')).toBeTruthy();
    expect(within(rows[0]).getByText('₫6,400,000')).toBeTruthy();
    expect(within(rows[0]).getByText('4 min ago')).toBeTruthy();
    expect(screen.getByText('Showing all 6 requests')).toBeTruthy();
  });

  it('shows Confirm and Decline on a request, switched off until the approve flow exists', async () => {
    renderPage();

    const row = (await screen.findAllByRole('listitem'))[0];

    expect((within(row).getByRole('button', { name: 'Confirm Nguyen Thi Mai' }) as HTMLButtonElement).disabled).toBe(true);
    expect((within(row).getByRole('button', { name: 'Decline Nguyen Thi Mai' }) as HTMLButtonElement).disabled).toBe(true);
  });

  it('switches tabs and shows that tab only, without actions on confirmed bookings', async () => {
    const user = userEvent.setup();
    renderPage();

    await user.click(await screen.findByRole('tab', { name: 'Confirmed 3' }));

    const rows = screen.getAllByRole('listitem');
    expect(rows.map((r) => within(r).getByText(/^(Bui|Ngo|Hoang) /).textContent)).toEqual(['Bui Quang Huy', 'Ngo Thi Lan', 'Hoang Van Nam']);
    expect(within(rows[0]).getByText('Confirmed')).toBeTruthy();
    expect(within(rows[0]).queryByRole('button')).toBeNull();
    expect(screen.getByText('Showing all 3 bookings')).toBeTruthy();
  });

  it('writes "Archived yesterday" with a small y in the middle of the sentence', async () => {
    const user = userEvent.setup();
    const yesterday: BookingService = {
      listBookings: async () =>
        (await createMockBookingService(0, () => NOW).listBookings()).map((b) =>
          b.archivedAt ? { ...b, archivedAt: new Date(NOW.getTime() - 30 * 3_600_000).toISOString() } : b,
        ),
    };
    renderPage(yesterday);

    await user.click(await screen.findByRole('tab', { name: 'Archived 1' }));

    expect(screen.getByText('Archived yesterday')).toBeTruthy();
  });

  it('gives only the rows that have buttons an actions area', async () => {
    const user = userEvent.setup();
    renderPage();

    expect((await screen.findAllByRole('listitem'))[0].querySelector('.bk-row__actions')).not.toBeNull();
    await user.click(screen.getByRole('tab', { name: 'Confirmed 3' }));
    for (const row of screen.getAllByRole('listitem')) {
      expect(row.querySelector('.bk-row__actions')).toBeNull();
    }
  });

  it('says who cancelled', async () => {
    const user = userEvent.setup();
    renderPage();

    await user.click(await screen.findByRole('tab', { name: 'Cancelled 2' }));

    const rows = screen.getAllByRole('listitem');
    expect(within(rows[0]).getByText('Cancelled by guest')).toBeTruthy(); // Do Thi Hoa, CANCELLED_BY_CUSTOMER
    expect(within(rows[1]).getByText('Cancelled by you')).toBeTruthy(); // Truong Minh Tam, CANCELLED_BY_PROVIDER
  });

  it('says "Guest" and keeps the buttons nameable when the booking has no guest name', async () => {
    const noName: BookingService = {
      listBookings: async () => (await createMockBookingService(0, () => NOW).listBookings()).map((b) => ({ ...b, customerName: null })),
    };
    renderPage(noName);

    const row = (await screen.findAllByRole('listitem'))[0];

    expect(within(row).getByText('Guest')).toBeTruthy();
    expect(within(row).getByRole('button', { name: 'Confirm Guest' })).toBeTruthy();
    expect(screen.queryByText(/null/)).toBeNull();
  });

  it('shows the archive with its own explanation and an Unarchive button', async () => {
    const user = userEvent.setup();
    renderPage();

    await user.click(await screen.findByRole('tab', { name: 'Archived 1' }));

    expect(screen.getByText(/Archived bookings are hidden from your lists/)).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Unarchive Vu Khanh Chi' })).toBeTruthy();
  });

  it('filters by property and recounts every tab', async () => {
    const user = userEvent.setup();
    renderPage();

    await user.selectOptions(await screen.findByLabelText('Property'), 'Old Town, Hoi An');

    expect(screen.getByRole('tab', { name: 'New requests 2' })).toBeTruthy();
    expect(screen.getByRole('tab', { name: 'Confirmed 1' })).toBeTruthy();
    expect(screen.getAllByRole('listitem')).toHaveLength(2);
    expect(screen.getByText(/2 new requests are waiting for you\. Guests have already paid/)).toBeTruthy();
    expect(screen.getByText('₫3,740,000')).toBeTruthy();
  });

  it('offers the property choice with the number of properties', async () => {
    renderPage();

    const select = (await screen.findByLabelText('Property')) as HTMLSelectElement;

    expect(Array.from(select.options).map((o) => o.textContent)).toEqual([
      'All properties (3)',
      'Riverside, Da Nang',
      'Old Town, Hoi An',
      'District 1, Ho Chi Minh City',
    ]);
  });

  it('says so when there are no new requests, and the button leads to the confirmed bookings', async () => {
    const user = userEvent.setup();
    const confirmedOnly: BookingService = {
      listBookings: async () => (await createMockBookingService(0, () => NOW).listBookings()).filter((b) => b.bookingStatus === 'APPROVED'),
    };
    renderPage(confirmedOnly);

    expect(await screen.findByText("You're all caught up.")).toBeTruthy();
    expect(screen.getByRole('heading', { name: 'No new requests' })).toBeTruthy();

    await user.click(screen.getByRole('button', { name: 'See confirmed bookings' }));

    expect(screen.getByRole('tab', { name: 'Confirmed 3', selected: true })).toBeTruthy();
    expect(screen.getAllByRole('listitem')).toHaveLength(3);
  });

  it('shows an empty tab with its own words and no button to somewhere else', async () => {
    const user = userEvent.setup();
    const none: BookingService = { listBookings: async () => [] };
    renderPage(none);

    await user.click(await screen.findByRole('tab', { name: 'Cancelled 0' }));

    expect(screen.getByRole('heading', { name: 'No cancelled bookings' })).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'See confirmed bookings' })).toBeNull();
  });

  it('keeps the tab and the property when the page is opened again', async () => {
    const user = userEvent.setup();
    const first = render(
      <BookingServiceProvider service={createMockBookingService(0, () => NOW)}>
        <BookingsOverviewPage now={NOW} />
      </BookingServiceProvider>,
    );
    await user.click(await screen.findByRole('tab', { name: 'Cancelled 2' }));
    first.unmount();

    renderPage();

    expect((await screen.findByRole('tab', { name: 'Cancelled 2' })).getAttribute('aria-selected')).toBe('true');
  });

  it('says it could not load, and Try again loads the bookings', async () => {
    const user = userEvent.setup();
    let calls = 0;
    renderPage({
      listBookings: (signal) => (++calls === 1 ? Promise.reject(new Error('down')) : createMockBookingService(0, () => NOW).listBookings(signal)),
    });

    expect((await screen.findByRole('alert')).textContent).toBe('We could not load your bookings.');
    expect(screen.queryByRole('tab')).toBeNull();

    await user.click(screen.getByRole('button', { name: 'Try again' }));

    expect(await screen.findByRole('tab', { name: 'New requests 6' })).toBeTruthy();
  });

  it('shows no guesses while loading', () => {
    renderPage({ listBookings: () => new Promise(() => {}) });

    expect(screen.getByText('Loading bookings…')).toBeTruthy();
    expect(screen.queryByRole('tab')).toBeNull();
    expect(screen.queryByText(/waiting for you/)).toBeNull();
  });
});
