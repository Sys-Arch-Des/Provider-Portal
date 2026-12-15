// The rooms of one property next to the summary of one of them, then its archived rooms.
import { useState } from 'react';
import { Button } from '../../../components/common/Button';
import type { Property } from '../hooks/useRooms';
import { ArchivedRooms } from './ArchivedRooms';
import { RoomList } from './RoomList';
import { RoomSummary } from './RoomSummary';

export function PropertyRooms({ property, onRetry }: { property: Property; onRetry: () => void }) {
  // Clicking a room opens its edit page, so the summary follows the pointer or keyboard focus instead.
  const [previewId, setPreviewId] = useState<string | null>(null);
  const { rooms, occupancy, archivedRooms } = property;

  if (!rooms) {
    return (
      <div className="rm-message">
        <p role="alert">We could not load the rooms of this property.</p>
        <Button onClick={onRetry}>Try again</Button>
      </div>
    );
  }

  const previewed = rooms.find((r) => r.roomId === previewId) ?? rooms.at(0);
  return (
    <div className="rm-layout">
      <div>
        {rooms.length > 0 ? (
          <RoomList rooms={rooms} occupancy={occupancy} onPreview={setPreviewId} />
        ) : (
          <p className="rm-empty">This property has no rooms yet.</p>
        )}
        <ArchivedRooms rooms={archivedRooms} />
      </div>
      {previewed && <RoomSummary room={previewed} />}
    </div>
  );
}
