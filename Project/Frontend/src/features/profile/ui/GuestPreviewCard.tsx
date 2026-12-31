// UI for "How guests see you". Data from useGuestPreview (headless).
import { Button } from '../../../components/common/Button';
import type { GuestPreview, LoadState } from '../hooks/useGuestPreview';

/** Names what is loading or missing: "reviews", "prices", "reviews and prices", or nothing. */
const partsIn = (state: LoadState, { reviewsState, roomsState }: GuestPreview) =>
  [reviewsState === state && 'reviews', roomsState === state && 'prices'].filter(Boolean).join(' and ');

export function GuestPreviewCard({ preview }: { preview: GuestPreview }) {
  const loading = partsIn('loading', preview);
  const missing = partsIn('error', preview);
  return (
    <article className="pp-card pp-preview" aria-label="Guest preview">
      <div className="pp-preview__photo">
        {preview.photoUrl ? <img src={preview.photoUrl} alt="" /> : <span>Property photo</span>}
      </div>
      <div className="pp-preview__body">
        <div className="pp-preview__head">
          <h3 className="pp-preview__title">{preview.title}</h3>
          {preview.rating !== null && (
            <span className="pp-preview__rating" aria-label={`Rated ${preview.rating} out of 5`}>
              {preview.rating.toFixed(1)}
            </span>
          )}
        </div>
        <p className="pp-muted">{preview.meta.join(' · ')}</p>
        {preview.amenities.length > 0 && <p className="pp-muted">{preview.amenities.join(' · ')}</p>}
        {preview.priceText && (
          <p className="pp-preview__price">
            <strong>{preview.priceText}</strong> <span className="pp-muted">per night, from</span>
          </p>
        )}
        {loading && (
          <p className="pp-muted" aria-busy="true">
            Loading {loading}…
          </p>
        )}
        {missing && (
          <div className="pp-card__retry">
            <p className="pp-muted" role="alert">
              {missing.charAt(0).toUpperCase() + missing.slice(1)} are unavailable right now.
            </p>
            <Button variant="link" onClick={preview.reloadStats}>
              Try again
            </Button>
          </div>
        )}
      </div>
    </article>
  );
}
