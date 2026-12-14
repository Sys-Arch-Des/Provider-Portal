// UI for "How guests see you". Data from useGuestPreview (headless).
import type { GuestPreview } from '../hooks/useGuestPreview';

export function GuestPreviewCard({ preview }: { preview: GuestPreview }) {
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
        {preview.statsUnavailable && (
          <p className="pp-muted">Reviews and prices are unavailable right now.</p>
        )}
      </div>
    </article>
  );
}
