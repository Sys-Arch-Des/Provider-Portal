// Page for SRS 2.4 "Rooms" (Figma "2.4 Rooms"): property tabs, the rooms of the open property, and a
// summary of one room. Data comes from useRooms; changes are made on the pages it links to.
import type { ReactNode } from 'react';
import { Link, useSearchParams } from 'react-router';
import { Button } from '../../../components/common/Button';
import { PageHeading } from '../../../components/common/PageHeading';
import { Tabs } from '../../../components/common/Tabs';
import { useRooms, type Property } from '../hooks/useRooms';
import { PropertyRooms } from './PropertyRooms';
import { plural } from './roomText';
import '../../../components/common/ui.css';
import './rooms.css';

function Summary({ properties, totalRooms }: { properties: Property[]; totalRooms: number | null }) {
  return (
    <>
      {plural(properties.length, 'property', 'properties')}
      {totalRooms !== null && ` · ${plural(totalRooms, 'room', 'rooms')}`}
      <span className="rm-wide-only"> · guests see a room only while it is open for booking</span>
      <span className="rm-phone-only">. Guests see a room only while it is open for booking.</span>
    </>
  );
}

/** notice: shown under the heading, for something another module has to tell the provider. */
export function RoomsOverviewPage({ notice }: { notice?: ReactNode }) {
  const rooms = useRooms();
  // The open property is in the URL, so Back from a room returns to the same tab.
  const [params, setParams] = useSearchParams();

  const properties = rooms.status === 'ready' ? rooms.properties : [];
  const open = properties.find((p) => p.branch.branchId === params.get('property')) ?? properties[0];

  return (
    <section className="ui-page rm-page" aria-busy={rooms.status === 'loading'}>
      <div className="rm-head">
        <PageHeading
          title="Rooms"
          lede={rooms.status === 'ready' && <Summary properties={properties} totalRooms={rooms.totalRooms} />}
        />
        <div className="rm-head__actions">
          <Link className="ui-btn ui-btn--secondary" to="/rooms/properties/new">
            Add a property
          </Link>
          <Link className="ui-btn ui-btn--primary"
            to={open ? `/rooms/new?property=${encodeURIComponent(open.branch.branchId)}` : '/rooms/new'}>
            Add a room
          </Link>
        </div>
      </div>

      {notice}
      {rooms.status === 'loading' && <p className="rm-message">Loading rooms…</p>}
      {rooms.status === 'error' && (
        <div className="rm-message">
          <p role="alert">We could not load your rooms.</p>
          <Button onClick={rooms.reload}>Try again</Button>
        </div>
      )}
      {rooms.status === 'ready' && !open && (
        <p className="rm-message">You have no properties yet. Add a property to start listing rooms.</p>
      )}
      {open && (
        <Tabs
          label="Properties"
          tabs={properties.map(({ branch, roomCount }) => ({
            value: branch.branchId,
            label: (
              <span>
                {branch.name}
                <span className="rm-wide-only">, {branch.cityName}</span>
              </span>
            ),
            count: roomCount ?? undefined,
          }))}
          value={open.branch.branchId}
          onChange={(property) => setParams({ property }, { replace: true, preventScrollReset: true })}
        >
          <PropertyRooms key={open.branch.branchId} property={open} onRetry={rooms.reload} />
        </Tabs>
      )}
    </section>
  );
}
