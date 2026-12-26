import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { RouterProvider, createMemoryRouter } from 'react-router';
import { beforeEach, describe, expect, it } from 'vitest';
import { ToastProvider } from '../components/common/Toast';
import { BookingDetailPage, BookingServiceProvider, BookingsOverviewPage, createMockBookingService, type BookingDetail, type BookingService } from '../features/bookings';
import { bookingFilterStore } from '../stores/bookingFilterStore';

const NOW = new Date('2027-01-08T09:00:00Z');
const mock = () => createMockBookingService(0, () => NOW);

function renderAt(path: string, methods: Partial<BookingService> = {}) {
  const router = createMemoryRouter(
    [
      { path: '/bookings', element: <BookingsOverviewPage now={NOW} /> },
      { path: '/bookings/:bookingId', element: <BookingDetailPage now={NOW} /> },
    ],
    { initialEntries: [path] },
  );
  render(
    <BookingServiceProvider service={{ ...mock(), ...methods }}>
      <ToastProvider>
        <RouterProvider router={router} />
      </ToastProvider>
    </BookingServiceProvider>,
  );
  return router;
}

/** The mock booking `id` with some fields changed. */
const changed = (id: string, fields: Partial<BookingDetail>) => ({
  getBooking: async () => ({ ...(await mock().getBooking(id)), ...fields }),
});

/** The value next to a label in the list of facts. */
const fact = (label: string) => screen.getByText(label, { selector: 'dt' }).nextElementSibling?.textContent;

beforeEach(() => {
  bookingFilterStore.setTab('new');
  bookingFilterStore.setBranch('all');
});

describe('Booking page', () => {
  it('opens from the list, and the back link returns to the same tab and property', async () => {
    const user = userEvent.setup();
    bookingFilterStore.setTab('confirmed');
    bookingFilterStore.setBranch('b-old-town');
    const router = renderAt('/bookings');

    await user.click(await screen.findByRole('link', { name: 'Ngo Thi Lan' }));
    expect(await screen.findByRole('heading', { level: 1, name: 'Ngo Thi Lan' })).toBeTruthy();
    expect(router.state.location.pathname).toBe('/bookings/bk-8');

    await user.click(screen.getByRole('link', { name: '‹ Confirmed bookings' }));
    expect((await screen.findByRole('tab', { name: 'Confirmed 1' })).getAttribute('aria-selected')).toBe('true');
    expect(screen.getAllByRole('listitem')).toHaveLength(1);
  });

  it('shows the stay, the price and the payment history of a confirmed booking', async () => {
    renderAt('/bookings/7f3a21c4-0000-4000-8000-000000000000', changed('bk-8', { bookingId: '7f3a21c4-0000-4000-8000-000000000000', quantity: 2 }));

    expect(await screen.findByText('Booking number 7F3A21')).toBeTruthy();
    expect(screen.getByText('Confirmed on 4 Jan')).toBeTruthy();
    expect(screen.getByText('Monday, January')).toBeTruthy(); // 18 Jan 2027
    expect(screen.getByText('Thursday, January')).toBeTruthy(); // 21 Jan 2027
    expect(fact('Rooms')).toBe('2 × Courtyard Twin, 3 nights');
    expect(fact('Guests')).toBe('2 adults');
    expect(fact('Guest')).toBe('Premium member');
    expect(fact('Price')).toBe('₫3,000,000, less 10% Premium discount');
    expect(fact('Reviews')).toBe('The guest can leave a review from 18 Jan');
    expect(fact('Total paid')).toBe('₫2,700,000');
    const steps = within(screen.getByRole('region', { name: 'Payment' })).getAllByRole('listitem');
    expect(steps).toHaveLength(2);
    // Times are on the property's clock (UTC+7).
    expect(within(steps[0]).getByText('Guest paid')).toBeTruthy();
    expect(within(steps[0]).getByText('4 Jan 12:00')).toBeTruthy();
    expect(within(steps[1]).getByText('You confirmed')).toBeTruthy();
    expect(within(steps[1]).getByText('4 Jan 13:30')).toBeTruthy();
  });

  it('shows a new request without a confirmation, a discount or a review', async () => {
    renderAt('/bookings/bk-1');

    expect(await screen.findByText('New request, 4 min ago')).toBeTruthy();
    expect(fact('Price')).toBe('₫6,400,000');
    expect(fact('Guests')).toBe('3 adults, 1 child');
    expect(screen.queryByText('Reviews')).toBeNull();
    expect(screen.queryByText('You confirmed')).toBeNull();
    expect(screen.getByText(/If this stay is cancelled/)).toBeTruthy();
  });

  it('does not talk about a future cancellation or a review when the booking is cancelled', async () => {
    renderAt('/bookings/bk-10');

    expect(await screen.findByText('Cancelled by guest')).toBeTruthy();
    expect(screen.queryByText(/If this stay is cancelled/)).toBeNull();
    expect(screen.queryByText('Reviews')).toBeNull();
  });

  it('says "Guest" when the booking has no guest name', async () => {
    renderAt('/bookings/bk-8', changed('bk-8', { customerName: null }));

    expect(await screen.findByRole('heading', { level: 1, name: 'Guest' })).toBeTruthy();
  });

  it('says when there is no such booking, with a link to Bookings', async () => {
    const router = renderAt('/bookings/unknown');

    expect(await screen.findByRole('heading', { level: 1, name: 'Booking not found' })).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Try again' })).toBeNull();
    await userEvent.click(screen.getByRole('link', { name: 'Go to Bookings' }));
    expect(router.state.location.pathname).toBe('/bookings');
  });

  it('offers "Try again" when the booking could not be loaded', async () => {
    let calls = 0;
    renderAt('/bookings/bk-8', { getBooking: (id) => (++calls === 1 ? Promise.reject(new Error('down')) : mock().getBooking(id)) });

    expect((await screen.findByRole('alert')).textContent).toBe('We could not load this booking.');
    await userEvent.click(screen.getByRole('button', { name: 'Try again' }));
    expect(await screen.findByRole('heading', { level: 1, name: 'Ngo Thi Lan' })).toBeTruthy();
  });
});
