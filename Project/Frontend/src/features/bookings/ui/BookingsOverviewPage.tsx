// Page for SRS 2.6 "Bookings" (Figma "2.6 New requests", "M · 2.6 New requests"): a property filter, status tabs
// and the bookings of the open tab. Data comes from useBookings, Confirm, Decline and Unarchive from useBookingActions; the page
// adds the Decline dialog (Figma 60:1691) and the messages.
import { useEffect, useRef } from 'react';
import { useNavigate } from 'react-router';
import { Button } from '../../../components/common/Button';
import { ConfirmDialog } from '../../../components/common/ConfirmDialog';
import { EmptyState } from '../../../components/common/EmptyState';
import { PageHeading } from '../../../components/common/PageHeading';
import { SelectField } from '../../../components/common/SelectField';
import { Tabs } from '../../../components/common/Tabs';
import { useToast } from '../../../components/common/Toast';
import { useConfirmDialog } from '../../../components/headless/useConfirmDialog';
import { ALL_PROPERTIES } from '../bookingList';
import { useBookingActions } from '../headless/useBookingActions';
import { useBookings, type BookingsState } from '../hooks/useBookings';
import { BOOKING_TABS, tabOf, type BookingListItem, type BookingTab } from '../types';
import { BookingRow } from './BookingRow';
import { EMPTY_STATE, archiveToast, declineDialog, footerText, leadText, outcomeToast } from './bookingText';
import '../../../components/common/ui.css';
import './bookings.css';

const STATE_HEADING: Record<BookingTab, string> = {
  new: 'Received',
  confirmed: 'Status',
  cancelled: 'Status',
  'checked-out': 'Status',
  archived: 'Archived',
};

type Ready = Extract<BookingsState, { status: 'ready' }>;

function Lead({ state, tab }: { state: Ready; tab: BookingTab }) {
  const { lead, paid } = leadText(tab, state.inProperty.filter((b) => tabOf(b) === 'new'));
  return (
    <>
      {lead}
      {paid && (
        <>
          {' '}
          <strong className="bk-lead__paid">{paid}</strong>.
        </>
      )}
    </>
  );
}

export function BookingsOverviewPage({ now }: { now?: Date }) {
  const { state, tab, setTab, setBranch, reload, refresh, apply } = useBookings();
  const { busyIds, confirm, cancel, unarchive } = useBookingActions({ apply, refresh });
  const dialog = useConfirmDialog();
  const toast = useToast();
  const navigate = useNavigate();
  const clock = now ?? new Date();

  const onConfirm = async (booking: BookingListItem) => {
    const outcome = await confirm(booking);
    if (!outcome) return;
    const view = { label: 'View booking', onClick: () => void navigate(`/bookings/${encodeURIComponent(booking.bookingId)}`) };
    toast.show({ ...outcomeToast('confirm', booking, outcome), ...(outcome.kind === 'done' && { action: view }) });
  };

  const onDecline = async (booking: BookingListItem) => {
    const answer = await dialog.confirm(declineDialog(booking));
    if (!answer.confirmed) return;
    const outcome = await cancel(booking, answer.reason ?? '');
    if (outcome) toast.show(outcomeToast('decline', booking, outcome));
  };

  const onUnarchive = async (booking: BookingListItem) => {
    const outcome = await unarchive(booking);
    if (outcome) toast.show(archiveToast('unarchive', booking, outcome));
  };

  return (
    <section className="ui-page bk-page" aria-busy={state.status === 'loading'}>
      <div className="bk-head">
        <PageHeading title="Bookings" lede={state.status === 'ready' && <Lead state={state} tab={tab} />} />
        {state.status === 'ready' && state.properties.length > 0 && (
          <SelectField
            className="bk-head__property"
            label="Property"
            value={state.branchId}
            onChange={setBranch}
            options={[
              { value: ALL_PROPERTIES, label: `All properties (${state.properties.length})` },
              ...state.properties.map((p) => ({ value: p.branchId, label: p.name })),
            ]}
          />
        )}
      </div>

      {state.status === 'loading' && <p className="bk-message">Loading bookings…</p>}
      {state.status === 'error' && (
        <div className="bk-message">
          <p role="alert">We could not load your bookings.</p>
          <Button onClick={reload}>Try again</Button>
        </div>
      )}
      {state.status === 'ready' && (
        <Tabs
          label="Booking status"
          tabs={BOOKING_TABS.map((t) => ({ ...t, count: state.counts[t.value] }))}
          value={tab}
          onChange={setTab}
        >
          <BookingList
            state={state}
            tab={tab}
            now={clock}
            busyIds={busyIds}
            onConfirm={(b) => void onConfirm(b)}
            onDecline={(b) => void onDecline(b)}
            onUnarchive={(b) => void onUnarchive(b)}
            onSeeConfirmed={() => setTab('confirmed')}
          />
        </Tabs>
      )}
      <ConfirmDialog dialog={dialog} />
    </section>
  );
}

interface BookingListProps {
  state: Ready;
  tab: BookingTab;
  now: Date;
  busyIds: ReadonlySet<string>;
  onConfirm: (booking: BookingListItem) => void;
  onDecline: (booking: BookingListItem) => void;
  onUnarchive: (booking: BookingListItem) => void;
  onSeeConfirmed: () => void;
}

function BookingList({ state, tab, now, busyIds, onConfirm, onDecline, onUnarchive, onSeeConfirmed }: BookingListProps) {
  const listRef = useRef<HTMLDivElement>(null);
  // The request that has focus, and its place in the list. Empty as soon as focus goes anywhere else.
  const focused = useRef<{ id: string; index: number } | null>(null);

  // A booking leaves the list with the button that had focus on it. Focus then goes to the booking that
  // took its place: to the row, not to its Confirm button, so a held or repeated Enter can't confirm the next guest too.
  useEffect(() => {
    const last = focused.current;
    if (!last) return;
    const index = state.visible.findIndex((b) => b.bookingId === last.id);
    if (index >= 0) {
      last.index = index;
      return;
    }
    focused.current = null;
    const rows = listRef.current?.querySelectorAll<HTMLElement>('.bk-row') ?? [];
    const next = rows[Math.min(last.index, rows.length - 1)] ?? listRef.current;
    next?.focus();
  }, [state.visible]);

  return (
    <div
      ref={listRef}
      tabIndex={-1}
      onFocus={(e) => {
        const index = [...e.currentTarget.querySelectorAll('.bk-row')].findIndex((row) => row.contains(e.target));
        focused.current = index < 0 ? null : { id: state.visible[index].bookingId, index };
      }}
      onBlur={() => {
        focused.current = null;
      }}
    >
      {state.visible.length === 0 ? (
        <EmptyState
          {...EMPTY_STATE[tab]}
          action={tab === 'new' && <Button onClick={onSeeConfirmed}>See confirmed bookings</Button>}
        />
      ) : (
        <div className="bk-list">
          <div className="bk-list__head" aria-hidden="true">
            <span>Check-in</span>
            <span>Guest</span>
            <span>Property</span>
            <span className="bk-list__head-total">Total</span>
            <span>{STATE_HEADING[tab]}</span>
          </div>
          <ul className="bk-list__rows">
            {state.visible.map((booking) => (
              <BookingRow
                key={booking.bookingId}
                booking={booking}
                tab={tab}
                now={now}
                busy={busyIds.has(booking.bookingId)}
                onConfirm={() => onConfirm(booking)}
                onDecline={() => onDecline(booking)}
                onUnarchive={() => onUnarchive(booking)}
              />
            ))}
          </ul>
          <p className="bk-footer">{footerText(tab, state.visible.length)}</p>
        </div>
      )}
    </div>
  );
}
