// Page for SRS 2.6 "Bookings" (Figma "2.6 New requests", "M · 2.6 New requests"): a property filter, status tabs
// and the bookings of the open tab. Data comes from useBookings; Confirm and Decline arrive with Sprint 2.
import { Button } from '../../../components/common/Button';
import { EmptyState } from '../../../components/common/EmptyState';
import { PageHeading } from '../../../components/common/PageHeading';
import { SelectField } from '../../../components/common/SelectField';
import { Tabs } from '../../../components/common/Tabs';
import { ALL_PROPERTIES } from '../bookingList';
import { useBookings, type BookingsState } from '../hooks/useBookings';
import { BOOKING_TABS, tabOf, type BookingTab } from '../types';
import { BookingRow } from './BookingRow';
import { EMPTY_STATE, footerText, leadText } from './bookingText';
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
  const { state, tab, setTab, setBranch, reload } = useBookings();
  const clock = now ?? new Date();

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
          <BookingList state={state} tab={tab} now={clock} onSeeConfirmed={() => setTab('confirmed')} />
        </Tabs>
      )}
    </section>
  );
}

function BookingList({ state, tab, now, onSeeConfirmed }: { state: Ready; tab: BookingTab; now: Date; onSeeConfirmed: () => void }) {
  if (state.visible.length === 0) {
    return (
      <EmptyState
        {...EMPTY_STATE[tab]}
        action={tab === 'new' && <Button onClick={onSeeConfirmed}>See confirmed bookings</Button>}
      />
    );
  }
  return (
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
          <BookingRow key={booking.bookingId} booking={booking} tab={tab} now={now} />
        ))}
      </ul>
      <p className="bk-footer">{footerText(tab, state.visible.length)}</p>
    </div>
  );
}
