// One booking (SRS 2.6; Figma "2.6 Booking detail" 9:1006, phone 67:1360): the stay, the price and the payment history,
// Cancel for a confirmed booking (dialog 9:1102, phone 67:1438), and Archive for one that is over (60:1847).
import { useRef, type RefObject } from 'react';
import { Link, useNavigate, useParams } from 'react-router';
import { Button } from '../../../components/common/Button';
import { ConfirmDialog } from '../../../components/common/ConfirmDialog';
import { PageHeading } from '../../../components/common/PageHeading';
import { Status } from '../../../components/common/Status';
import { useToast } from '../../../components/common/Toast';
import { useConfirmDialog } from '../../../components/headless/useConfirmDialog';
import { formatMoney } from '../../../utils/money';
import { useBookingActions } from '../headless/useBookingActions';
import { useBooking } from '../hooks/useBooking';
import { tabOf, type BookingDetail } from '../types';
import { BACK_LABEL, bookingNumber, canArchive, canCancel, momentText, paymentNotice, paymentSteps, priceText, reviewText, roomsText, stayDate, statusOf } from './bookingDetailText';
import { MONEY_RETURN_NOT_LOADED, archiveToast, cancelDialog, cancelToast, guestName, guestsText } from './bookingText';
import '../../../components/common/ui.css';
import './booking-detail.css';

export function BookingDetailPage({ now }: { now?: Date }) {
  const { bookingId = '' } = useParams();
  // The key makes another booking a new page, so a cancel that is still running can't touch it.
  return <BookingView key={bookingId} bookingId={bookingId} now={now ?? new Date()} />;
}

function BookingView({ bookingId, now }: { bookingId: string; now: Date }) {
  const { state, tab, showInList, retry, apply, refresh } = useBooking(bookingId);
  const { busyIds, cancel, archive, unarchive } = useBookingActions({ apply, refresh });
  const dialog = useConfirmDialog();
  const toast = useToast();
  const navigate = useNavigate();
  const page = useRef<HTMLElement>(null);
  const guest = useRef<HTMLHeadingElement>(null);

  const onCancel = async (booking: BookingDetail) => {
    const answer = await dialog.confirm(cancelDialog(booking));
    if (!answer.confirmed) return;
    const outcome = await cancel(booking, answer.reason ?? '');
    if (!outcome) return;
    toast.show(cancelToast(booking, outcome));
    // The button goes away with the focus on it, so focus moves to the guest's name, or to the page when
    // the booking is gone too.
    const gone = outcome.kind === 'changed' && !outcome.booking;
    if (gone) page.current?.focus();
    else if (outcome.kind === 'done' || outcome.kind === 'changed') guest.current?.focus();
    // The answer has only the new status; the time and the money return come with the booking itself.
    if (outcome.kind === 'done' && !(await refresh()) && page.current) toast.show(MONEY_RETURN_NOT_LOADED);
  };

  // Archive and Unarchive open the list on the tab the booking is in now.
  const onArchive = async (booking: BookingDetail) => {
    const action = booking.archivedAt ? 'unarchive' : 'archive';
    const outcome = await (booking.archivedAt ? unarchive(booking) : archive(booking));
    if (!outcome) return;
    toast.show(archiveToast(action, booking, outcome));
    // No page any more: the provider has moved on, so leave them where they are.
    if (!page.current) return;
    if (outcome.kind === 'done') {
      showInList(action === 'archive' ? 'archived' : tabOf({ ...booking, archivedAt: null }), booking.branchId);
      void navigate('/bookings');
    } else if (outcome.kind === 'changed') page.current.focus();
  };

  return (
    <section ref={page} tabIndex={-1} className="bd-page" aria-busy={state.status === 'loading'}>
      <Link className="bd-back" to="/bookings">‹ {BACK_LABEL[tab]}</Link>
      {state.status === 'loading' && <p>Loading the booking…</p>}
      {state.status === 'error' && (
        <>
          <p role="alert">We could not load this booking.</p>
          <Button onClick={retry}>Try again</Button>
        </>
      )}
      {state.status === 'not-found' && (
        <PageHeading
          title="Booking not found"
          lede={<>We can’t find a booking at this address. <Link to="/bookings">Go to Bookings</Link></>}
        />
      )}
      {state.status === 'ready' && (
        <Detail
          booking={state.booking}
          now={now}
          guestRef={guest}
          busy={busyIds.has(state.booking.bookingId)}
          onCancel={() => void onCancel(state.booking)}
          onArchive={() => void onArchive(state.booking)}
        />
      )}
      <ConfirmDialog dialog={dialog} />
    </section>
  );
}

interface DetailProps {
  booking: BookingDetail;
  now: Date;
  guestRef: RefObject<HTMLHeadingElement | null>;
  busy: boolean;
  onCancel: () => void;
  onArchive: () => void;
}

function Detail({ booking, now, guestRef, busy, onCancel, onArchive }: DetailProps) {
  const status = statusOf(booking, now);
  const review = reviewText(booking);
  const notice = paymentNotice(booking);

  return (
    <div className="bd-detail">
      <header className="bd-head">
        {/* The booking has no room photo yet, so this is the placeholder of the Figma frame. */}
        <div className="bd-head__photo" aria-hidden="true">Room</div>
        <div className="bd-head__text">
          <p className="bd-head__number">Booking number {bookingNumber(booking.bookingId)}</p>
          <h1 ref={guestRef} tabIndex={-1} className="bd-head__guest">{guestName(booking)}</h1>
          <Status tone={status.tone}>{status.text}</Status>
        </div>
      </header>
      {canCancel(booking, now) && (
        <div className="bd-action">
          {/* aria-disabled instead of disabled, so focus stays on the button while it works. */}
          <Button className="bd-cancel" aria-disabled={busy || undefined} onClick={busy ? undefined : onCancel}>
            Cancel booking
          </Button>
        </div>
      )}
      {(booking.archivedAt || canArchive(booking)) && (
        <div className="bd-action">
          <Button aria-disabled={busy || undefined} onClick={busy ? undefined : onArchive}>
            {booking.archivedAt ? 'Unarchive' : 'Archive'}
          </Button>
        </div>
      )}

      <div className="bd-columns">
        <section className="bd-stay" aria-label="Stay">
          <div className="bd-dates">
            <StayDate label="Check-in" date={booking.checkIn} />
            <span className="bd-dates__arrow" aria-hidden="true">→</span>
            <StayDate label="Check-out" date={booking.checkOut} />
          </div>
          <dl className="bd-facts">
            <Fact label="Rooms">{roomsText(booking)}</Fact>
            <Fact label="Guests">{guestsText(booking)}</Fact>
            <Fact label="Guest">{booking.membership === 'PREMIUM' ? 'Premium member' : 'Standard member'}</Fact>
            <Fact label="Price">{priceText(booking)}</Fact>
            {review && <Fact label="Reviews">{review}</Fact>}
            <div className="bd-fact bd-fact--total">
              <dt>Total paid</dt>
              <dd>{formatMoney(booking.totalAmount)}</dd>
            </div>
          </dl>
        </section>

        <section className="bd-payment" aria-labelledby="bd-payment-title">
          <h2 id="bd-payment-title" className="bd-payment__title">Payment</h2>
          <ol className="bd-steps">
            {paymentSteps(booking).map((step) => (
              <li key={step.title} className={`bd-step bd-step--${step.state}`}>
                <span className="bd-step__dot" aria-hidden="true" />
                <div className="bd-step__text">
                  <p className="bd-step__title">{step.title}</p>
                  <p className="bd-step__note">{step.text}</p>
                </div>
                {step.at ? (
                  <time className="bd-step__time" dateTime={step.at}>{momentText(step.at, booking.propertyTimeZone)}</time>
                ) : (
                  <span className="bd-step__time">pending</span>
                )}
              </li>
            ))}
          </ol>
          {notice && <p className={`bd-notice bd-notice--${notice.tone}`}>{notice.text}</p>}
        </section>
      </div>
    </div>
  );
}

function StayDate({ label, date }: { label: string; date: string }) {
  const { day, long, short } = stayDate(date);
  return (
    <p className="bd-date">
      <span className="ui-visually-hidden">{label} </span>
      <span className="bd-date__day">{day}</span>{' '}
      {/* The stylesheet shows one of the two. */}
      <span className="bd-date__long">{long}</span>
      <span className="bd-date__short">{short}</span>
    </p>
  );
}

function Fact({ label, children }: { label: string; children: string }) {
  return (
    <div className="bd-fact">
      <dt>{label}</dt>
      <dd>{children}</dd>
    </div>
  );
}
