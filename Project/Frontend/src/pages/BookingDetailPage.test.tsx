import { act, render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { RouterProvider, createMemoryRouter } from 'react-router';
import { beforeEach, describe, expect, it } from 'vitest';
import { ToastProvider } from '../components/common/Toast';
import { BookingDetailPage, BookingServiceProvider, BookingsOverviewPage, createMockBookingService, type BookingDetail, type BookingService, type MoneyReturn } from '../features/bookings';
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
    await user.type(within(dialog()).getByRole('textbox', { name: 'Reason (required)' }), message);
    await user.click(within(dialog()).getByRole('button', { name: 'Cancel and return money' }));
  }

  /** One mock for the whole test, so an action changes what is read later. */
  function lanWith(methods: (service: BookingService) => Partial<BookingService> = () => ({})) {
    const service = mock();
    return renderAt('/bookings/bk-8', { ...service, ...methods(service) });
  }

  it('cancels with a reason that the guest does not see: the page shows it, Cancel is gone and focus is on the guest', async () => {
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
    const reason = within(dialog()).getByRole('textbox', { name: 'Reason (required)', description: /The guest doesn’t see it\./ });
    await user.type(reason, '   ');
    expect(accept.disabled).toBe(true);
    await user.type(reason, 'A pipe burst.');
    await user.click(accept);

    expect(await screen.findByText('Booking cancelled. Ngo Thi Lan gets ₫2,700,000 back.')).toBeTruthy();
    expect(sent).toEqual(['bk-8', 'A pipe burst.']);
    // The time and the money return are read after the answer.
    expect(await screen.findByText('Cancelled by you on 8 Jan.')).toBeTruthy();
    expect(screen.getByText('Money return started')).toBeTruthy();
    expect(screen.queryByText(/^We couldn’t load the money return/)).toBeNull();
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
    expect(await screen.findByText(/^Cancelled by you/)).toBeTruthy();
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
    expect(screen.getByText(/^Cancelled by guest/)).toBeTruthy();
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
    expect(screen.getByText(/^Cancelled by you/)).toBeTruthy();
  });

  it('says so when the money return could not be loaded after the cancel', async () => {
    const user = userEvent.setup();
    let down = false;
    lanWith((service) => ({
      getBooking: (id) => (down ? Promise.reject(new Error('down')) : service.getBooking(id)),
      cancel: (id, message) => ((down = true), service.cancel(id, message)),
    }));

    await cancelWith(user, 'Sorry');

    expect(await screen.findByText('We couldn’t load the money return. Reload the page to see it.')).toBeTruthy();
    expect(screen.getByText(/^Booking cancelled\./)).toBeTruthy();
    expect(screen.getByText('Cancelled by you.')).toBeTruthy();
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
    await user.type(screen.getByRole('textbox', { name: 'Reason (required)' }), 'Sorry');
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

describe('a cancelled booking', () => {
  const CANCELLED: Partial<BookingDetail> = {
    bookingStatus: 'CANCELLED_BY_PROVIDER',
    quantity: 2,
    cancelledAt: '2027-01-12T02:15:00Z',
  };
  const moneyReturn = (fields: Partial<MoneyReturn>): MoneyReturn => ({
    status: 'PENDING', reference: null, failureCode: null, updatedAt: '2027-01-12T02:22:00Z', ...fields,
  });
  const open = (fields: Partial<BookingDetail>) => renderAt('/bookings/bk-8', changed('bk-8', { ...CANCELLED, ...fields }));
  const steps = async () => within(await screen.findByRole('region', { name: 'Payment' })).getAllByRole('listitem');

  it('shows the cancellation and a pending money return as two steps', async () => {
    open({ moneyReturn: moneyReturn({ reference: 'RP-7F3A21-1' }) });

    const [, , cancelled, returned] = await steps();
    expect(within(cancelled).getByText('You cancelled')).toBeTruthy();
    expect(within(cancelled).getByText('The rooms are free again. The guest was told in the RoomScanner app.')).toBeTruthy();
    expect(within(cancelled).getByText('12 Jan 09:15')).toBeTruthy();
    expect(within(returned).getByText('Money return started')).toBeTruthy();
    expect(within(returned).getByText('₫2,700,000 from your account back to the guest. Separate transfer, not a card refund. Ref RP-7F3A21-1.')).toBeTruthy();
    expect(within(returned).getByText('pending')).toBeTruthy();
    expect(screen.getByText('Cancelled by you on 12 Jan.')).toBeTruthy();
    expect(screen.getByText(/as soon as PayPal confirms/)).toBeTruthy();
    expect(fact('Reviews')).toBe('Cancelled stays can’t be reviewed');
    expect(screen.queryByText(/If this stay is cancelled/)).toBeNull();
  });

  it('shows a result that is not known yet as pending, never as returned or failed', async () => {
    open({ moneyReturn: moneyReturn({ status: 'UNKNOWN_REQUIRES_RECONCILIATION' }) });

    expect(within((await steps())[3]).getByText('pending')).toBeTruthy();
    expect(screen.queryByText(/Money returned|failed/)).toBeNull();
  });

  it('shows returned money with the time and the reference', async () => {
    open({ moneyReturn: moneyReturn({ status: 'SUCCEEDED', reference: 'RP-7F3A21-1' }) });

    const returned = (await steps())[3];
    expect(within(returned).getByText('PayPal sent ₫2,700,000 to the guest. Ref RP-7F3A21-1.')).toBeTruthy();
    expect(within(returned).getByText('12 Jan 09:22')).toBeTruthy();
    expect(screen.getByText('Cancelled by you on 12 Jan. Money returned.')).toBeTruthy();
    expect(screen.getByText('Done. The original payment and the return are both kept on this booking.')).toBeTruthy();
  });

  it.each([
    ['RECEIVER_UNREGISTERED', 'PayPal: the receiving account can’t accept payments (RECEIVER_UNREGISTERED).'],
    ['SOMETHING_NEW', 'The money could not be sent back (SOMETHING_NEW).'],
    [null, 'The money could not be sent back.'],
  ])('shows a failed return with the reason %s, while the cancellation stays done', async (failureCode, text) => {
    open({ moneyReturn: moneyReturn({ status: 'FAILED', failureCode }) });

    const [, , cancelled, returned] = await steps();
    expect(within(returned).getByText('Money return failed')).toBeTruthy();
    expect(within(returned).getByText(text)).toBeTruthy();
    expect(returned.className).toContain('bd-step--failed');
    expect(cancelled.className).toContain('bd-step--done');
    expect(screen.getByText('Cancelled by you on 12 Jan. Money return failed.')).toBeTruthy();
    // A failed return is final in the contract, so the page must not promise a resend.
    expect(screen.queryByText(/resend/)).toBeNull();
    expect(screen.getByText(/The booking stays cancelled/)).toBeTruthy();
  });

  it('does not promise the money again when another return was already made', async () => {
    open({ moneyReturn: moneyReturn({ status: 'FAILED', failureCode: 'ALREADY_RETURNED' }) });

    expect(within((await steps())[3]).getByText('Another return for this payment was already made or sent (ALREADY_RETURNED).')).toBeTruthy();
    expect(screen.getByText('The booking stays cancelled. No second transfer was made.')).toBeTruthy();
    expect(screen.queryByText(/support will arrange/)).toBeNull();
  });

  it('shows a return that is not supported, without naming PayPal', async () => {
    open({ moneyReturn: moneyReturn({ status: 'UNSUPPORTED' }) });

    const returned = (await steps())[3];
    expect(within(returned).getByText('Return not supported')).toBeTruthy();
    expect(within(returned).getByText('We can’t send money from your account yet, so no transfer was made.')).toBeTruthy();
    expect(screen.getByText('The booking stays cancelled. RoomScanner support will arrange the guest’s money with you directly.')).toBeTruthy();
    expect(screen.getByText('Cancelled by you on 12 Jan. Return not supported.')).toBeTruthy();
    expect(screen.queryByText(/VNPAY/)).toBeNull();
  });

  it('shows the guest’s own cancellation with the reason', async () => {
    renderAt('/bookings/bk-10');

    const cancelled = (await steps())[2];
    expect(within(cancelled).getByText('The guest cancelled')).toBeTruthy();
    expect(within(cancelled).getByText('Reason: “Our flight was moved.” The room is free again.')).toBeTruthy();
    expect(screen.getByText('Cancelled by guest on 5 Jan.')).toBeTruthy();
    expect(screen.getByText(/You don’t need to approve a guest’s cancellation/)).toBeTruthy();
  });

  it('says when the guest cancelled before the provider confirmed', async () => {
    renderAt('/bookings/bk-10', changed('bk-10', { approvedAt: null, cancellationReason: null }));

    expect(within((await steps())[1]).getByText('Before you could confirm. The room is free again.')).toBeTruthy();
    expect(screen.queryByText('You confirmed')).toBeNull();
  });

  it('calls it a decline when the booking was never confirmed', async () => {
    renderAt('/bookings/bk-11');

    expect(await screen.findByText('You declined')).toBeTruthy();
    expect(screen.queryByText('You confirmed')).toBeNull();
  });

  it('shows no money step when no money goes back', async () => {
    open({ moneyReturn: null });

    expect(await steps()).toHaveLength(3);
    expect(screen.getByText('Cancelled by you on 12 Jan.')).toBeTruthy();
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

describe('Archive and Unarchive', () => {
  const button = (name: 'Archive' | 'Unarchive') => screen.findByRole('button', { name });

  /** One mock for the whole test, so an action changes what is read later. */
  function open(id: string, methods: (service: BookingService) => Partial<BookingService> = () => ({})) {
    const service = mock();
    return { service, router: renderAt(`/bookings/${id}`, { ...service, ...methods(service) }) };
  }

  it('archives a cancelled booking: the list opens on Archived, and the status and the money stay as they were', async () => {
    const { service, router } = open('bk-11');
    const before = await service.getBooking('bk-11');

    await userEvent.click(await button('Archive'));

    expect(await screen.findByRole('tab', { name: 'Archived 2', selected: true })).toBeTruthy();
    expect(router.state.location.pathname).toBe('/bookings');
    expect(screen.getByRole('link', { name: 'Truong Minh Tam' })).toBeTruthy();
    expect(screen.getByRole('tab', { name: 'Cancelled 1' })).toBeTruthy();
    expect(screen.getByText('Booking archived. Nothing changes for the guest or the money.')).toBeTruthy();
    expect(await service.getBooking('bk-11')).toEqual({ ...before, archivedAt: NOW.toISOString() });
  });

  it('unarchives from the page: the list opens on the tab of its status', async () => {
    open('bk-14');

    await userEvent.click(await button('Unarchive'));

    expect(await screen.findByRole('tab', { name: 'Checked out 3', selected: true })).toBeTruthy();
    expect(screen.getByRole('link', { name: 'Vu Khanh Chi' })).toBeTruthy();
    expect(screen.getByText('Booking unarchived. It’s back in Checked out.')).toBeTruthy();
  });

  it.each([['bk-10', 'one the guest cancelled', true], ['bk-12', 'a past stay', true], ['bk-1', 'a new request', false], ['bk-8', 'a confirmed booking', false]])(
    'is offered only when the booking is over: %s, %s',
    async (id, _what, offered) => {
      open(id);

      await screen.findByText('Total paid');
      expect(screen.queryByRole('button', { name: 'Archive' }) !== null).toBe(offered);
    },
  );

  it('offers only Unarchive on an archived booking, also on a confirmed one', async () => {
    renderAt('/bookings/bk-8', changed('bk-8', { archivedAt: '2027-01-07T09:00:00Z' }));

    await button('Unarchive');
    expect(screen.queryByRole('button', { name: 'Cancel booking' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Archive' })).toBeNull();
  });

  it.each(['its own property', 'another property'])('opens the list with the booking in it when the filter is on %s', async (filter) => {
    const { service } = open('bk-11');
    const bookings = await service.listBookings();
    const { branchId } = await service.getBooking('bk-11');
    const other = bookings.find((b) => b.branchId !== branchId)!.branchId;
    bookingFilterStore.setBranch(filter === 'another property' ? other : branchId);

    await userEvent.click(await button('Archive'));

    expect(await screen.findByRole('link', { name: 'Truong Minh Tam' })).toBeTruthy();
    expect(bookingFilterStore.get().branchId).toBe(filter === 'another property' ? 'all' : branchId);
  });

  it('works once: a second click while it runs does nothing', async () => {
    let calls = 0;
    let finish: () => void = () => {};
    open('bk-11', (service) => ({
      archive: async (id) => {
        calls++;
        await new Promise<void>((resolve) => (finish = resolve));
        return service.archive(id);
      },
    }));

    await userEvent.click(await button('Archive'));
    expect((await button('Archive')).getAttribute('aria-disabled')).toBe('true');
    await userEvent.click(await button('Archive'));
    expect(calls).toBe(1);

    finish();
    expect(await screen.findByRole('tab', { name: 'Archived 2', selected: true })).toBeTruthy();
  });

  it('says it can’t tell when the booking can’t be read either', async () => {
    let down = false;
    const { router } = open('bk-11', (service) => ({
      getBooking: (id) => (down ? Promise.reject(new Error('down')) : service.getBooking(id)),
      archive: () => ((down = true), Promise.reject(new Error('down'))),
    }));

    await userEvent.click(await button('Archive'));

    expect(await screen.findByText('We can’t tell if the booking of Truong Minh Tam was archived. Reload the page to check.')).toBeTruthy();
    expect(router.state.location.pathname).toBe('/bookings/bk-11');
  });

  it('keeps the page and the button when archiving failed', async () => {
    const { router } = open('bk-11', () => ({ archive: () => Promise.reject(new Error('down')) }));

    await userEvent.click(await button('Archive'));

    expect((await screen.findByRole('alert')).textContent).toBe('We couldn’t archive the booking of Truong Minh Tam. Please try again.');
    expect(router.state.location.pathname).toBe('/bookings/bk-11');
    expect(document.activeElement).toBe(await button('Archive'));
  });

  it.each([['bk-11', 'Archive', 'Archived 2'], ['bk-14', 'Unarchive', 'Checked out 3']] as const)(
    'counts as done when only the answer got lost: %s, %s',
    async (id, name, tab) => {
      const loseAnswer = (action: BookingService['archive']) => async (bookingId: string) => {
        await action(bookingId);
        throw new Error('connection lost');
      };
      open(id, (service) => ({ archive: loseAnswer(service.archive), unarchive: loseAnswer(service.unarchive) }));

      await userEvent.click(await button(name));

      expect(await screen.findByRole('tab', { name: tab, selected: true })).toBeTruthy();
      expect(screen.getByText(new RegExp(`^Booking ${name.toLowerCase()}d\\.`))).toBeTruthy();
    },
  );

  it('keeps focus on the page when the booking is gone', async () => {
    let gone = false;
    const missing = () => Promise.reject(new HttpError(404, { code: 'BOOKING_NOT_FOUND', message: 'x', retryable: false }));
    open('bk-11', (service) => ({
      getBooking: (id) => (gone ? missing() : service.getBooking(id)),
      archive: () => ((gone = true), missing()),
    }));

    await userEvent.click(await button('Archive'));

    const title = await screen.findByRole('heading', { level: 1, name: 'Booking not found' });
    expect(document.activeElement).toBe(title.closest('section'));
  });

  it('leaves the provider where they are when they moved on before the answer', async () => {
    let finish: () => void = () => {};
    const { router } = open('bk-11', (service) => ({
      archive: async (id) => {
        await new Promise<void>((resolve) => (finish = resolve));
        return service.archive(id);
      },
    }));

    await userEvent.click(await button('Archive'));
    await act(() => router.navigate('/bookings/bk-8'));
    await act(async () => finish());

    expect(await screen.findByText(/^Booking archived\./)).toBeTruthy();
    expect(router.state.location.pathname).toBe('/bookings/bk-8');
  });

  it('unarchives from the list: the row leaves, the tab stays, and focus stays in the list', async () => {
    bookingFilterStore.setTab('archived');
    renderAt('/bookings');

    await userEvent.click(await screen.findByRole('button', { name: 'Unarchive Vu Khanh Chi' }));

    expect(await screen.findByText('Nothing archived')).toBeTruthy();
    expect(screen.getByRole('tab', { name: 'Archived 0', selected: true })).toBeTruthy();
    expect(screen.getByRole('tab', { name: 'Checked out 3' })).toBeTruthy();
    expect(screen.getByText('Booking unarchived. It’s back in Checked out.')).toBeTruthy();
    expect(document.activeElement?.contains(screen.getByText('Nothing archived'))).toBe(true);
    expect(document.activeElement).not.toBe(document.body);
  });
});
