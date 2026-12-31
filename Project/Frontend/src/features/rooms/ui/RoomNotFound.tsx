// Shown instead of a room that does not exist, by Edit a room and the archived room page. No "Try again": it can't help.
import { Link } from 'react-router';

export function RoomNotFound({ children }: { children: string }) {
  return (
    <main className="re-page">
      <h1 className="re-title">Room not found</h1>
      <p className="re-message">{children} <Link to="/rooms">Go to Rooms</Link></p>
    </main>
  );
}
