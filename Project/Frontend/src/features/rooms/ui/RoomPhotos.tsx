// The Photos block of "2.4 Edit a room": thumbnails, then a dashed "+ Add" tile, then the hint.
// The hook decides what a tile is (saved, waiting for the room to be saved, uploading); this only shows it.
import type { InputHTMLAttributes, Ref } from 'react';
import type { PhotoTile } from '../hooks/useRoomPhotos';
import './room-photos.css';

export interface RoomPhotosProps {
  tiles: PhotoTile[];
  canAdd: boolean;
  error: string | null;
  open: () => void;
  inputProps: InputHTMLAttributes<HTMLInputElement> & { ref: Ref<HTMLInputElement> };
  onRemove: (key: string) => void;
  /** Class of the "Photos" heading, so it matches the page's other section labels. */
  labelClassName: string;
}

const STATE_TEXT: Record<PhotoTile['state'], string | null> = {
  saved: null,
  waiting: null,
  uploading: 'Uploading…',
  removing: 'Removing…',
};

export function RoomPhotos({ tiles, canAdd, error, open, inputProps, onRemove, labelClassName }: RoomPhotosProps) {
  return (
    <section aria-labelledby="rp-label">
      <h2 id="rp-label" className={labelClassName}>Photos</h2>
      <ul className="rp-grid">
        {tiles.map((tile, i) => {
          const label = `Photo ${i + 1}${i === 0 ? ' (cover)' : ''}`;
          const stateText = STATE_TEXT[tile.state];
          return (
            <li key={tile.key} className="rp-tile" aria-busy={stateText ? true : undefined}>
              {tile.src && <img src={tile.src} alt={tile.alt || label} />}
              {stateText && <span className="rp-tile__state">{stateText}</span>}
              {(tile.state === 'saved' || tile.state === 'waiting') && (
                <button type="button" className="rp-tile__remove" aria-label={`Remove ${label.toLowerCase()}`}
                  onClick={() => onRemove(tile.key)}>
                  <span aria-hidden="true">×</span>
                </button>
              )}
            </li>
          );
        })}
        {canAdd && (
          <li className="rp-tile rp-tile--add">
            <button type="button" className="rp-add" onClick={open}>+ Add</button>
          </li>
        )}
      </ul>
      <input {...inputProps} aria-label="Choose photos" />
      <p className="rp-hint">JPG or PNG, at least 1600 px wide. The first photo shows in search.</p>
      {error && <p className="rp-error" role="alert">{error}</p>}
    </section>
  );
}
