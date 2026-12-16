// One booking in the list (Figma "Booking row" 3:149, "Mobile booking card" 63:150). One markup for both: the
// stylesheet lays it out as a table row on wide screens and as a card on phones.
import { Button } from '../../../components/common/Button';
import { Status } from '../../../components/common/Status';
import { formatMoney } from '../../../utils/money';
import type { BookingListItem, BookingTab } from '../types';
import { checkInDay, guestName, moneyNote, roomText, stayText, timeAgo } from './bookingText';

// Confirm, Decline and Unarchive are built, but there is no endpoint behind them until Sprint 2 (approve and decline).
const SOON = 'Available in Sprint 2';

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
    case 'archived': {
      const when = timeAgo(booking.archivedAt ?? booking.receivedAt, now, booking.propertyTimeZone);
      // "Archived yesterday", not "Archived Yesterday": the word is capitalised only at the start of a sentence.
      return <Status tone="muted">Archived {when === 'Yesterday' ? 'yesterday' : when}</Status>;
    }
  }
}

function Actions({ tab, guest }: { tab: BookingTab; guest: string }) {
  if (tab === 'new') {
    return (
      <>
        <Button variant="primary" disabled title={SOON} aria-label={`Confirm ${guest}`}>
          Confirm
        </Button>
        <Button className="bk-decline" disabled title={SOON} aria-label={`Decline ${guest}`}>
          Decline
        </Button>
      </>
    );
  }
  if (tab === 'archived') {
    return (
      <Button disabled title={SOON} aria-label={`Unarchive ${guest}`}>
        Unarchive
      </Button>
    );
  }
  return null;
}

export function BookingRow({ booking, tab, now }: { booking: BookingListItem; tab: BookingTab; now: Date }) {
  return (
    <li className={['bk-row', `bk-row--${tab}`].join(' ')}>
      <div className="bk-row__date">
        <span className="bk-row__day">{checkInDay(booking)}</span>
        <span className="bk-row__span">{stayText(booking)}</span>
      </div>
      <div className="bk-row__guest">
        <span className="bk-row__name">{guestName(booking)}</span>
        <span className="bk-row__room">{roomText(booking)}</span>
      </div>
      <span className="bk-row__property">
        {booking.branchAddress}
        {/* Phones show the time here, as in Figma, instead of a status column. */}
        {tab === 'new' && <span className="bk-row__ago"> · {timeAgo(booking.receivedAt, now, booking.propertyTimeZone)}</span>}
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
          <Actions tab={tab} guest={guestName(booking)} />
        </div>
      )}
    </li>
  );
}
