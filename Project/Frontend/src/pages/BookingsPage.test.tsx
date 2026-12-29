import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router';
import { beforeEach, describe, expect, it } from 'vitest';
import { ToastProvider } from '../components/common/Toast';
import { HttpError } from '../services/http/httpClient';
import { BookingServiceProvider, createMockBookingService, type BookingService } from '../features/bookings';
import { bookingFilterStore } from '../stores/bookingFilterStore';
import { BookingsOverviewPage } from '../features/bookings/ui/BookingsOverviewPage';

const NOW = new Date('2027-01-08T09:00:00Z');

function renderPage(service: BookingService = createMockBookingService(0, () => NOW)) {
  return render(
    <BookingServiceProvider service={service}>
      <ToastProvider>
        <MemoryRouter>
          <BookingsOverviewPage now={NOW} />
        </MemoryRouter>
      </ToastProvider>
    </BookingServiceProvider>,
  );
}

/** A full service where a test replaces only the methods it is about. */
const stub = (methods: Partial<BookingService>): BookingService => ({ ...createMockBookingService(0, () => NOW), ...methods });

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
    const yesterday = stub({
      listBookings: async () =>
        (await createMockBookingService(0, () => NOW).listBookings()).map((b) =>
          b.archivedAt ? { ...b, archivedAt: new Date(NOW.getTime() - 30 * 3_600_000).toISOString() } : b,
        ),
    });
    renderPage(yesterday);

    await user.click(await screen.findByRole('tab', { name: 'Archived 1' }));

    expect(screen.getByText('Archived yesterday')).toBeTruthy();
    expect(screen.getByText('· archived yesterday')).toBeTruthy(); // on phones, after the property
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
    const noName = stub({
      listBookings: async () => (await createMockBookingService(0, () => NOW).listBookings()).map((b) => ({ ...b, customerName: null })),
    });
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
    const confirmedOnly = stub({
      listBookings: async () => (await createMockBookingService(0, () => NOW).listBookings()).filter((b) => b.bookingStatus === 'APPROVED'),
    });
    renderPage(confirmedOnly);

    expect(await screen.findByText("You're all caught up.")).toBeTruthy();
    expect(screen.getByRole('heading', { name: 'No new requests' })).toBeTruthy();

    await user.click(screen.getByRole('button', { name: 'See confirmed bookings' }));

    expect(screen.getByRole('tab', { name: 'Confirmed 3', selected: true })).toBeTruthy();
    expect(screen.getAllByRole('listitem')).toHaveLength(3);
  });

  it('shows an empty tab with its own words and no button to somewhere else', async () => {
    const user = userEvent.setup();
    const none = stub({ listBookings: async () => [] });
    renderPage(none);

    await user.click(await screen.findByRole('tab', { name: 'Cancelled 0' }));

    expect(screen.getByRole('heading', { name: 'No cancelled bookings' })).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'See confirmed bookings' })).toBeNull();
  });

  it('keeps the tab and the property when the page is opened again', async () => {
    const user = userEvent.setup();
    const first = renderPage();
    await user.click(await screen.findByRole('tab', { name: 'Cancelled 2' }));
    first.unmount();

    renderPage();

    expect((await screen.findByRole('tab', { name: 'Cancelled 2' })).getAttribute('aria-selected')).toBe('true');
  });

  it('says it could not load, and Try again loads the bookings', async () => {
    const user = userEvent.setup();
    let calls = 0;
    renderPage(
      stub({
        listBookings: (signal) => (++calls === 1 ? Promise.reject(new Error('down')) : createMockBookingService(0, () => NOW).listBookings(signal)),
      }),
    );

    expect((await screen.findByRole('alert')).textContent).toBe('We could not load your bookings.');
    expect(screen.queryByRole('tab')).toBeNull();

    await user.click(screen.getByRole('button', { name: 'Try again' }));

    expect(await screen.findByRole('tab', { name: 'New requests 6' })).toBeTruthy();
  });

  it('shows no guesses while loading', () => {
    renderPage(stub({ listBookings: () => new Promise(() => {}) }));

    expect(screen.getByText('Loading bookings…')).toBeTruthy();
    expect(screen.queryByRole('tab')).toBeNull();
    expect(screen.queryByText(/waiting for you/)).toBeNull();
  });
});

describe('Confirm and Decline', () => {
  const confirmMai = () => screen.findByRole('button', { name: 'Confirm Nguyen Thi Mai' });
  const declineMai = () => screen.findByRole('button', { name: 'Decline Nguyen Thi Mai' });
  const refusal = (status: number, code: string) => new HttpError(status, { code, message: code, retryable: false });

  it('confirms a request: it moves to Confirmed, the counts change, and focus goes to the next request', async () => {
    const user = userEvent.setup();
    renderPage();

    await user.click(await confirmMai());

    const message = await screen.findByText('Booking confirmed. Nguyen Thi Mai gets an email.');
    expect(message.textContent).not.toMatch(/payout/i);
    expect(screen.getByRole('tab', { name: 'New requests 5' })).toBeTruthy();
    expect(screen.queryByText('Nguyen Thi Mai')).toBeNull();
    // The row, not its Confirm button: a held Enter must not confirm the next guest.
    expect(document.activeElement).toBe(screen.getAllByRole('listitem')[0]);
    await user.keyboard('{Enter}');
    expect(screen.getByRole('tab', { name: 'New requests 5' })).toBeTruthy();

    await user.click(screen.getByRole('tab', { name: 'Confirmed 4' }));
    expect(screen.getByText('Nguyen Thi Mai')).toBeTruthy();
  });

  it('works on one request once: a busy row takes no second click', async () => {
    const user = userEvent.setup();
    let calls = 0;
    let finish: () => void = () => {};
    const mock = createMockBookingService(0, () => NOW);
    renderPage(
      stub({
        approve: async (id) => {
          calls++;
          await new Promise<void>((resolve) => (finish = resolve));
          return mock.approve(id);
        },
      }),
    );

    await user.click(await confirmMai());
    await user.click(await confirmMai());
    await user.click(await declineMai());

    expect(calls).toBe(1);
    expect(screen.queryByRole('alertdialog')).toBeNull();
    expect((await confirmMai()).getAttribute('aria-disabled')).toBe('true');
    expect(screen.getByRole('button', { name: 'Confirm Tran Minh Duc' }).getAttribute('aria-disabled')).toBeNull();

    finish();
    expect(await screen.findByRole('tab', { name: 'New requests 5' })).toBeTruthy();
  });

  it('declines with a reason that the guest does not see: the request moves to Cancelled', async () => {
    const user = userEvent.setup();
    const sent: string[] = [];
    const mock = createMockBookingService(0, () => NOW);
    renderPage({
      ...mock,
      cancel: (...args) => {
        sent.push(...args);
        return mock.cancel(...args);
      },
    });

    await user.click(await declineMai());

    const dialog = screen.getByRole('alertdialog', { name: 'Decline Nguyen Thi Mai’s request?' });
    expect(
      within(dialog).getByText(
        '12–16 Jan · 2 × Deluxe Double. The rooms become free again, and the guest gets ₫6,400,000 back as a separate transfer from your account.',
      ),
    ).toBeTruthy();
    const accept = within(dialog).getByRole('button', { name: 'Decline and return money' }) as HTMLButtonElement;
    expect(accept.disabled).toBe(true);
    const reason = within(dialog).getByRole('textbox', { name: 'Reason (required)', description: /The guest doesn’t see it\./ });
    await user.type(reason, '  We are closed that week.  ');
    await user.click(accept);

    expect(await screen.findByText('Request declined. Nguyen Thi Mai gets ₫6,400,000 back.')).toBeTruthy();
    expect(sent).toEqual(['bk-1', 'We are closed that week.', 'PENDING']);
    expect(screen.getByRole('tab', { name: 'New requests 5' })).toBeTruthy();
    expect(screen.getByRole('tab', { name: 'Cancelled 3' })).toBeTruthy();
  });

  it('changes nothing when the provider keeps the request, and gives focus back', async () => {
    const user = userEvent.setup();
    renderPage();

    await user.click(await declineMai());
    await user.click(screen.getByRole('button', { name: 'Keep request' }));

    expect(screen.queryByRole('alertdialog')).toBeNull();
    expect(screen.getByRole('tab', { name: 'New requests 6' })).toBeTruthy();
    expect(document.activeElement).toBe(await declineMai());
  });

  it('does not cancel a booking that a colleague confirmed while this list was open', async () => {
    const user = userEvent.setup();
    const mock = createMockBookingService(0, () => NOW);
    renderPage(mock);

    await user.click(await declineMai());
    await mock.approve('bk-1');
    await user.type(screen.getByRole('textbox', { name: 'Reason (required)' }), 'Full');
    await user.click(screen.getByRole('button', { name: 'Decline and return money' }));

    expect(
      await screen.findByText('This booking just changed: it was already confirmed, so nothing was cancelled. We’ve updated your list.'),
    ).toBeTruthy();
    expect((await mock.getBooking('bk-1')).bookingStatus).toBe('APPROVED');
    expect(screen.getByRole('tab', { name: 'New requests 5' })).toBeTruthy();
    expect(screen.getByRole('tab', { name: 'Confirmed 4' })).toBeTruthy();
  });

  it('says the booking changed, and shows the new list, when the guest cancelled first', async () => {
    const user = userEvent.setup();
    const mock = createMockBookingService(0, () => NOW);
    let cancelled = false;
    renderPage({
      ...mock,
      listBookings: async () =>
        (await mock.listBookings()).map((b) =>
          cancelled && b.bookingId === 'bk-1' ? { ...b, bookingStatus: 'CANCELLED_BY_CUSTOMER' as const, reservationVersion: 2 } : b,
        ),
      approve: async () => {
        cancelled = true;
        throw refusal(409, 'BOOKING_NOT_PENDING');
      },
    });

    await user.click(await confirmMai());

    expect(await screen.findByText('This booking just changed: Nguyen Thi Mai cancelled it. We’ve updated your list.')).toBeTruthy();
    expect(screen.getByRole('tab', { name: 'New requests 5' })).toBeTruthy();
    expect(screen.getByRole('tab', { name: 'Cancelled 3' })).toBeTruthy();
  });

  it('counts as confirmed when only the answer was lost', async () => {
    const user = userEvent.setup();
    const mock = createMockBookingService(0, () => NOW);
    renderPage({
      ...mock,
      approve: async (id) => {
        await mock.approve(id);
        throw new Error('connection lost');
      },
    });

    await user.click(await confirmMai());

    expect(await screen.findByText('Booking confirmed. Nguyen Thi Mai gets an email.')).toBeTruthy();
    expect(screen.getByRole('tab', { name: 'Confirmed 4' })).toBeTruthy();
  });

  it('keeps the request after another failure, and a second try works', async () => {
    const user = userEvent.setup();
    const mock = createMockBookingService(0, () => NOW);
    let calls = 0;
    renderPage({ ...mock, approve: (id) => (++calls === 1 ? Promise.reject(refusal(503, 'TEMPORARILY_UNAVAILABLE')) : mock.approve(id)) });

    await user.click(await confirmMai());
    expect(await screen.findByText('We couldn’t confirm the request from Nguyen Thi Mai. Please try again.')).toBeTruthy();
    expect(screen.getByRole('tab', { name: 'New requests 6' })).toBeTruthy();
    await waitFor(async () => expect((await confirmMai()).getAttribute('aria-disabled')).toBeNull());

    await user.click(await confirmMai());
    expect(await screen.findByRole('tab', { name: 'New requests 5' })).toBeTruthy();
  });

  it('says so when the payment has not arrived', async () => {
    const user = userEvent.setup();
    renderPage(stub({ approve: () => Promise.reject(refusal(409, 'PAYMENT_NOT_RECEIVED')) }));

    await user.click(await confirmMai());

    expect(await screen.findByText('The payment from Nguyen Thi Mai hasn’t arrived yet, so this booking can’t be confirmed.')).toBeTruthy();
  });

  /** Approve answers only when the test says so. */
  function heldApprove() {
    const mock = createMockBookingService(0, () => NOW);
    const finish = new Map<string, () => void>();
    const service = stub({
      approve: async (id) => {
        await new Promise<void>((resolve) => finish.set(id, resolve));
        return mock.approve(id);
      },
    });
    return { service, finish: (id: string) => finish.get(id)?.() };
  }

  it('leaves focus alone when the provider has moved on', async () => {
    const user = userEvent.setup();
    const { service, finish } = heldApprove();
    renderPage(service);

    await user.click(await confirmMai());
    await user.click(document.body); // an empty area: nothing has focus now
    finish('bk-1');

    await screen.findByRole('tab', { name: 'New requests 5' });
    expect(document.activeElement).toBe(document.body);
  });

  it('keeps focus on a request while another one leaves, and then goes to the one after it', async () => {
    const user = userEvent.setup();
    const { service, finish } = heldApprove();
    renderPage(service);
    await user.click(await confirmMai());
    const second = screen.getByRole('button', { name: 'Confirm Tran Minh Duc' });
    await user.click(second);

    finish('bk-1');
    await screen.findByRole('tab', { name: 'New requests 5' });
    expect(document.activeElement).toBe(second);

    finish('bk-2');
    await screen.findByRole('tab', { name: 'New requests 4' });
    expect(within(document.activeElement as HTMLElement).getByText('Le Hoang Anh')).toBeTruthy();
  });

  it('keeps focus in the list area after the last request', async () => {
    const user = userEvent.setup();
    const mock = createMockBookingService(0, () => NOW);
    renderPage({ ...mock, listBookings: async () => (await mock.listBookings()).slice(0, 1) });

    await user.click(await confirmMai());

    expect(await screen.findByRole('heading', { name: 'No new requests' })).toBeTruthy();
    expect(document.activeElement).not.toBe(document.body);
  });

  it('does not guess when neither the action nor the list answers', async () => {
    const user = userEvent.setup();
    const mock = createMockBookingService(0, () => NOW);
    let calls = 0;
    renderPage({
      ...mock,
      listBookings: () => (++calls === 1 ? mock.listBookings() : Promise.reject(new Error('down'))),
      approve: () => Promise.reject(new Error('down')),
    });

    await user.click(await confirmMai());

    expect(await screen.findByText('We can’t tell if the request from Nguyen Thi Mai was confirmed. Reload the page to check.')).toBeTruthy();
    expect(screen.getByRole('tab', { name: 'New requests 6' })).toBeTruthy();
  });

  it('says so when the booking is not in the list any more', async () => {
    const user = userEvent.setup();
    const mock = createMockBookingService(0, () => NOW);
    let calls = 0;
    renderPage({
      ...mock,
      listBookings: async () => (await mock.listBookings()).slice(++calls === 1 ? 0 : 1),
      approve: () => Promise.reject(refusal(404, 'BOOKING_NOT_FOUND')),
    });

    await user.click(await confirmMai());

    expect(await screen.findByText('This booking just changed: it is not a new request any more. We’ve updated your list.')).toBeTruthy();
    expect(screen.getByRole('tab', { name: 'New requests 5' })).toBeTruthy();
  });
});

describe('Unarchive in the list', () => {
  const unarchive = () => screen.findByRole('button', { name: 'Unarchive Vu Khanh Chi' });

  it('works once: a busy row takes no second click', async () => {
    const user = userEvent.setup();
    const mock = createMockBookingService(0, () => NOW);
    let calls = 0;
    let finish: () => void = () => {};
    bookingFilterStore.setTab('archived');
    renderPage({
      ...mock,
      unarchive: async (id) => {
        calls++;
        await new Promise<void>((resolve) => (finish = resolve));
        return mock.unarchive(id);
      },
    });

    await user.click(await unarchive());
    expect((await unarchive()).getAttribute('aria-disabled')).toBe('true');
    await user.click(await unarchive());
    expect(calls).toBe(1);

    finish();
    expect(await screen.findByRole('tab', { name: 'Archived 0' })).toBeTruthy();
  });

  /** Confirming always fails, so the list is read again; the answer has the archive as it was at the start. */
  function withOldList() {
    const mock = createMockBookingService(0, () => NOW);
    const old = mock.listBookings();
    let answer: () => void = () => {};
    let calls = 0;
    renderPage({
      ...mock,
      listBookings: async () => {
        if (++calls > 1) await new Promise<void>((resolve) => (answer = resolve));
        return old;
      },
      approve: () => Promise.reject(new Error('down')),
    });
    return () => answer();
  }
  const confirmFails = async (user: ReturnType<typeof userEvent.setup>) => {
    await user.click(await screen.findByRole('tab', { name: /^New requests/ }));
    await user.click(screen.getByRole('button', { name: 'Confirm Nguyen Thi Mai' }));
  };
  const unarchiveChi = async (user: ReturnType<typeof userEvent.setup>) => {
    await user.click(await screen.findByRole('tab', { name: 'Archived 1' }));
    await user.click(await unarchive());
    await screen.findByRole('tab', { name: 'Archived 0' });
  };

  it('is not undone by a list that was asked for before it', async () => {
    const user = userEvent.setup();
    const answer = withOldList();

    await confirmFails(user);
    await unarchiveChi(user);
    answer();

    expect(await screen.findByText(/^We couldn’t confirm/)).toBeTruthy();
    expect(screen.getByRole('tab', { name: 'Archived 0' })).toBeTruthy();
    expect(screen.getByRole('tab', { name: 'Checked out 3' })).toBeTruthy();
  });

  it('gives way to a list that was asked for after it', async () => {
    const user = userEvent.setup();
    const answer = withOldList();

    await unarchiveChi(user);
    await confirmFails(user);
    answer();

    expect(await screen.findByRole('tab', { name: 'Archived 1' })).toBeTruthy();
  });
});
