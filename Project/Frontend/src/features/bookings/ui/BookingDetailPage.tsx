// One booking (SRS 2.6; Figma "2.6 Booking detail" 9:1006, phone 67:1360): the stay, the price and the payment history.
import { Link, useParams } from 'react-router';
import { Button } from '../../../components/common/Button';
import { PageHeading } from '../../../components/common/PageHeading';
import { Status } from '../../../components/common/Status';
import { formatMoney } from '../../../utils/money';
import { useBooking } from '../hooks/useBooking';
import type { BookingDetail } from '../types';
import { BACK_LABEL, bookingNumber, momentText, paymentSteps, priceText, reviewText, roomsText, stayDate, statusOf } from './bookingDetailText';
import { guestName, guestsText } from './bookingText';
import '../../../components/common/ui.css';
import './booking-detail.css';

export function BookingDetailPage({ now }: { now?: Date }) {
  const { bookingId = '' } = useParams();
  const { state, tab, retry } = useBooking(bookingId);

  return (
    <section className="bd-page" aria-busy={state.status === 'loading'}>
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
      {state.status === 'ready' && <Detail booking={state.booking} now={now ?? new Date()} />}
    </section>
  );
}

function Detail({ booking, now }: { booking: BookingDetail; now: Date }) {
  const status = statusOf(booking, now);
  const review = reviewText(booking);
  const active = booking.bookingStatus === 'PENDING' || booking.bookingStatus === 'APPROVED';

  return (
    <>
      <header className="bd-head">
        {/* The booking has no room photo yet, so this is the placeholder of the Figma frame. */}
        <div className="bd-head__photo" aria-hidden="true">Room</div>
        <div className="bd-head__text">
          <p className="bd-head__number">Booking number {bookingNumber(booking.bookingId)}</p>
          <h1 className="bd-head__guest">{guestName(booking)}</h1>
          <Status tone={status.tone}>{status.text}</Status>
        </div>
      </header>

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
              <li key={step.title} className="bd-step">
                <span className="bd-step__dot" aria-hidden="true" />
                <div className="bd-step__text">
                  <p className="bd-step__title">{step.title}</p>
                  <p className="bd-step__note">{step.text}</p>
                </div>
                <time className="bd-step__time" dateTime={step.at}>{momentText(step.at, booking.propertyTimeZone)}</time>
              </li>
            ))}
          </ol>
          {active && (
            <p className="bd-notice">
              If this stay is cancelled, the guest’s money goes back as a separate transfer from your property’s account. You’ll see that transfer here.
            </p>
          )}
        </section>
      </div>
    </>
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
