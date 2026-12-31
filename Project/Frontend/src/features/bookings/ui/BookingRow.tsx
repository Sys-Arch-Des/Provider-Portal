// One booking in the list (Figma "Booking row" 3:149, "Mobile booking card" 63:150). One markup for both: the
// stylesheet lays it out as a table row on wide screens and as a card on phones.
import { Link } from 'react-router';
import { Button } from '../../../components/common/Button';
import { Status } from '../../../components/common/Status';
import { formatMoney } from '../../../utils/money';
import type { BookingListItem, BookingTab } from '../types';
import { checkInDay, guestName, moneyNote, roomText, stayText, timeAgo } from './bookingText';
import { propertyName } from '../bookingList';

export interface RowActions {
  /** An action on this booking is running, so its buttons do nothing. */
  busy: boolean;
  onConfirm: () => void;
  onDecline: () => void;
  onUnarchive: () => void;
}

/** "yesterday" with a small y: it comes after "Archived". */
function archivedWhen(booking: BookingListItem, now: Date) {
  return timeAgo(booking.archivedAt ?? booking.receivedAt, now, booking.propertyTimeZone).replace('Yesterday', 'yesterday');
}

function State({ booking, tab, now }: { booking: BookingListItem; tab: BookingTab; now: Date }) {
  switch (tab) {
    case 'new':
      return <Status tone="new-request">{timeAgo(booking.receivedAt, now, booking.propertyTimeZone)}</Status>;
    case 'confirmed':
      return <Status tone="ok">Confirmed</Status>;
    case 'cancelled':
      return (
        <Status tone="danger">{booking.bookingStatus === 'CANCELLED_BY_CUSTOMER' ? 'Cancelled by guest' : 'Cancelled by you'}</Status>
      );
    case 'checked-out':
      return <Status tone="muted">Checked out</Status>;
    case 'archived':
      return <Status tone="muted">Archived {archivedWhen(booking, now)}</Status>;
  }
}

function Actions({ tab, guest, busy, onConfirm, onDecline, onUnarchive }: { tab: BookingTab; guest: string } & RowActions) {
  if (tab === 'new') {
    return (
      <>
        {/* aria-disabled instead of disabled, so focus stays on the button while it works. */}
        <Button variant="primary" aria-disabled={busy || undefined} aria-label={`Confirm ${guest}`} onClick={busy ? undefined : onConfirm}>
          Confirm
        </Button>
        <Button className="bk-decline" aria-disabled={busy || undefined} aria-label={`Decline ${guest}`} onClick={busy ? undefined : onDecline}>
          Decline
        </Button>
      </>
    );
  }
  if (tab === 'archived') {
    return (
      <Button aria-disabled={busy || undefined} aria-label={`Unarchive ${guest}`} onClick={busy ? undefined : onUnarchive}>
        Unarchive
      </Button>
    );
  }
  return null;
}

export function BookingRow({ booking, tab, now, ...actions }: { booking: BookingListItem; tab: BookingTab; now: Date } & RowActions) {
  return (
    <li className={['bk-row', `bk-row--${tab}`].join(' ')} tabIndex={-1} aria-busy={actions.busy || undefined}>
      <div className="bk-row__date">
        <span className="bk-row__day">{checkInDay(booking)}</span>
        <span className="bk-row__span">{stayText(booking)}</span>
      </div>
      <div className="bk-row__guest">
        {/* The link covers the whole row (bookings.css); the buttons lie above it. */}
        <Link className="bk-row__name" to={`/bookings/${encodeURIComponent(booking.bookingId)}`}>
          {guestName(booking)}
        </Link>
        <span className="bk-row__room">{roomText(booking)}</span>
      </div>
      <span className="bk-row__property">
        {propertyName(booking)}
        {/* Phones show the time here, as in Figma, instead of a status column. */}
        {tab === 'new' && <span className="bk-row__ago"> · {timeAgo(booking.receivedAt, now, booking.propertyTimeZone)}</span>}
        {tab === 'archived' && <span className="bk-row__ago"> · archived {archivedWhen(booking, now)}</span>}
      </span>
      <div className="bk-row__total">
        <span className="bk-row__amount">{formatMoney(booking.totalAmount)}</span>
        <span className="bk-row__note">{moneyNote(booking)}</span>
      </div>
      <div className="bk-row__state">
        <State booking={booking} tab={tab} now={now} />
      </div>
      {/* Only rows with buttons get the area, so the other rows have no empty space under them. */}
      {(tab === 'new' || tab === 'archived') && (
        <div className="bk-row__actions">
          <Actions tab={tab} guest={guestName(booking)} {...actions} />
        </div>
      )}
    </li>
  );
}
