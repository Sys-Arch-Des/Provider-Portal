import { act, render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { RouterProvider, createMemoryRouter } from 'react-router';
import { beforeEach, describe, expect, it } from 'vitest';
import { ToastProvider } from '../components/common/Toast';
import { BookingDetailPage, BookingServiceProvider, BookingsOverviewPage, createMockBookingService, type BookingDetail, type BookingService } from '../features/bookings';
import { HttpError } from '../services/http/httpClient';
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
    expect(screen.getByText('Confirmed on 4 Jan.')).toBeTruthy();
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

describe('Cancel booking', () => {
  const cancelButton = () => screen.findByRole('button', { name: 'Cancel booking' });
  const dialog = () => screen.getByRole('alertdialog', { name: 'Cancel Ngo Thi Lan’s stay?' });

  async function cancelWith(user: ReturnType<typeof userEvent.setup>, message: string) {
    await user.click(await cancelButton());
    await user.type(within(dialog()).getByLabelText(/Message to the guest/), message);
    await user.click(within(dialog()).getByRole('button', { name: 'Cancel and return money' }));
  }

  /** One mock for the whole test, so an action changes what is read later. */
  function lanWith(methods: (service: BookingService) => Partial<BookingService> = () => ({})) {
    const service = mock();
    return renderAt('/bookings/bk-8', { ...service, ...methods(service) });
  }

  it('cancels with a message to the guest: the page shows it, Cancel is gone and focus is on the guest', async () => {
    const user = userEvent.setup();
    const sent: string[] = [];
    lanWith((service) => ({
      cancel: (id, message) => {
        sent.push(id, message);
        return service.cancel(id, message);
      },
    }));

    await user.click(await cancelButton());
    expect(
      within(dialog()).getByText('18–21 Jan · Courtyard Twin. The room becomes free again, and the guest gets ₫2,700,000 back as a separate transfer from your account.'),
    ).toBeTruthy();
    const accept = within(dialog()).getByRole('button', { name: 'Cancel and return money' }) as HTMLButtonElement;
    expect(accept.disabled).toBe(true);
    await user.type(within(dialog()).getByLabelText(/Message to the guest/), '   ');
    expect(accept.disabled).toBe(true);
    await user.type(within(dialog()).getByLabelText(/Message to the guest/), 'A pipe burst.');
    await user.click(accept);

    expect(await screen.findByText('Booking cancelled. Ngo Thi Lan gets ₫2,700,000 back.')).toBeTruthy();
    expect(sent).toEqual(['bk-8', 'A pipe burst.']);
    expect(screen.getByText('Cancelled by you')).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Cancel booking' })).toBeNull();
    expect(document.activeElement).toBe(screen.getByRole('heading', { level: 1 }));
  });

  it('changes nothing with "Keep booking", and gives focus back', async () => {
    const user = userEvent.setup();
    let calls = 0;
    lanWith((service) => ({ cancel: (...args) => (calls++, service.cancel(...args)) }));

    await user.click(await cancelButton());
    await user.click(within(dialog()).getByRole('button', { name: 'Keep booking' }));

    expect(screen.queryByRole('alertdialog')).toBeNull();
    expect(calls).toBe(0);
    expect(screen.getByText('Confirmed on 4 Jan.')).toBeTruthy();
    expect(document.activeElement).toBe(await cancelButton());
  });

  it.each([['bk-1', 'a new request'], ['bk-10', 'a cancelled booking'], ['bk-12', 'a past stay']])('is not offered on %s, %s', async (id) => {
    renderAt(`/bookings/${id}`);

    await screen.findByText('Total paid');
    expect(screen.queryByRole('button', { name: 'Cancel booking' })).toBeNull();
  });

  it('works once: a second click while it runs does nothing', async () => {
    const user = userEvent.setup();
    let finish: () => void = () => {};
    lanWith((service) => ({
      cancel: async (id, message) => {
        await new Promise<void>((resolve) => (finish = resolve));
        return service.cancel(id, message);
      },
    }));

    await cancelWith(user, 'Sorry');
    expect((await cancelButton()).getAttribute('aria-disabled')).toBe('true');
    await user.click(await cancelButton());
    expect(screen.queryByRole('alertdialog')).toBeNull();

    finish();
    expect(await screen.findByText('Cancelled by you')).toBeTruthy();
  });

  it('says so when the guest cancelled first, and shows the booking as it is now', async () => {
    const user = userEvent.setup();
    let guestCancelled = false;
    lanWith((service) => ({
      getBooking: async (id) => {
        const booking = await service.getBooking(id);
        return guestCancelled ? { ...booking, bookingStatus: 'CANCELLED_BY_CUSTOMER', reservationVersion: 2 } : booking;
      },
      cancel: () => {
        guestCancelled = true;
        return Promise.reject(new HttpError(409, { code: 'BOOKING_NOT_CANCELLABLE', message: 'x', retryable: false }));
      },
    }));

    await cancelWith(user, 'Sorry');

    expect(await screen.findByText('This booking just changed: Ngo Thi Lan cancelled it. We’ve updated the page.')).toBeTruthy();
    expect(screen.getByText('Cancelled by guest')).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Cancel booking' })).toBeNull();
  });

  it('counts as cancelled when only the answer got lost', async () => {
    const user = userEvent.setup();
    lanWith((service) => ({
      cancel: async (id, message) => {
        await service.cancel(id, message);
        throw new Error('connection lost');
      },
    }));

    await cancelWith(user, 'Sorry');

    expect(await screen.findByText(/^Booking cancelled\./)).toBeTruthy();
    expect(screen.getByText('Cancelled by you')).toBeTruthy();
  });

  it('keeps the booking and the button when cancelling failed', async () => {
    const user = userEvent.setup();
    lanWith(() => ({ cancel: () => Promise.reject(new Error('down')) }));

    await cancelWith(user, 'Sorry');

    expect((await screen.findByRole('alert')).textContent).toBe('We couldn’t cancel the stay of Ngo Thi Lan. Please try again.');
    expect(screen.getByText('Confirmed on 4 Jan.')).toBeTruthy();
    expect((await cancelButton()).getAttribute('aria-disabled')).toBeNull();
    expect(document.activeElement).toBe(await cancelButton());
  });

  it('keeps focus on the page when the booking is gone', async () => {
    const user = userEvent.setup();
    let gone = false;
    const missing = () => Promise.reject(new HttpError(404, { code: 'BOOKING_NOT_FOUND', message: 'x', retryable: false }));
    lanWith((service) => ({
      getBooking: (id) => (gone ? missing() : service.getBooking(id)),
      cancel: () => {
        gone = true;
        return missing();
      },
    }));

    await cancelWith(user, 'Sorry');

    const title = await screen.findByRole('heading', { level: 1, name: 'Booking not found' });
    expect(document.activeElement).toBe(title.closest('section'));
  });

  it('says it can’t tell when the booking can’t be read either', async () => {
    const user = userEvent.setup();
    let down = false;
    lanWith((service) => ({
      getBooking: (id) => (down ? Promise.reject(new Error('down')) : service.getBooking(id)),
      cancel: () => {
        down = true;
        return Promise.reject(new Error('down'));
      },
    }));

    await cancelWith(user, 'Sorry');

    expect(await screen.findByText(/We can’t tell if the stay of Ngo Thi Lan was cancelled/)).toBeTruthy();
    expect(screen.getByRole('heading', { level: 1, name: 'Ngo Thi Lan' })).toBeTruthy();
  });
});

describe('leaving while a cancel runs', () => {
  /** Cancels bk-8, moves to bk-9 before the answer, then lets it answer. */
  async function cancelThenLeave(answer: 'works' | 'fails') {
    const user = userEvent.setup();
    const service = mock();
    let finish: () => void = () => {};
    const router = renderAt('/bookings/bk-8', {
      ...service,
      cancel: async (id, message) => {
        await new Promise<void>((resolve) => (finish = resolve));
        if (answer === 'fails') throw new Error('down');
        return service.cancel(id, message);
      },
    });
    await user.click(await screen.findByRole('button', { name: 'Cancel booking' }));
    await user.type(screen.getByLabelText(/Message to the guest/), 'Sorry');
    await user.click(screen.getByRole('button', { name: 'Cancel and return money' }));
    await act(() => router.navigate('/bookings/bk-9'));
    await screen.findByRole('heading', { level: 1, name: 'Hoang Van Nam' });
    const back = screen.getByRole('link', { name: /^‹/ });
    back.focus();
    finish();
    await screen.findByText(answer === 'works' ? /^Booking cancelled/ : /^We couldn’t cancel/);
    return back;
  }

  it.each(['works', 'fails'] as const)('does not touch the booking that is open now when the cancel %s', async (answer) => {
    const back = await cancelThenLeave(answer);

    expect(screen.getByRole('heading', { level: 1, name: 'Hoang Van Nam' })).toBeTruthy();
    expect(document.activeElement).toBe(back);
  });
});

describe('the message after Confirm in the list', () => {
  it('has no "View booking" when confirming failed', async () => {
    const user = userEvent.setup();
    renderAt('/bookings', { ...mock(), approve: () => Promise.reject(new Error('down')) });

    await user.click(await screen.findByRole('button', { name: 'Confirm Nguyen Thi Mai' }));

    expect(await screen.findByText(/^We couldn’t confirm/)).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'View booking' })).toBeNull();
  });

  it('opens the booking with "View booking"', async () => {
    const user = userEvent.setup();
    const service = mock();
    renderAt('/bookings', service);

    await user.click(await screen.findByRole('button', { name: 'Confirm Nguyen Thi Mai' }));
    await user.click(await screen.findByRole('button', { name: 'View booking' }));

    expect(await screen.findByRole('heading', { level: 1, name: 'Nguyen Thi Mai' })).toBeTruthy();
    expect(screen.getByText('Confirmed on 8 Jan.')).toBeTruthy();
  });
});
