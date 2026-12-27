// UI for the partner sharing (PMS) summary. Data from usePartnerSharing.
import { Button } from '../../../components/common/Button';
import type { PartnerSharingSummary } from '../hooks/usePartnerSharing';

export interface PartnerSharingCardProps {
  sharing: PartnerSharingSummary;
  manageHref: string;
}

export function PartnerSharingCard({ sharing, manageHref }: PartnerSharingCardProps) {
  if (sharing.state === 'loading') {
    return (
      <div className="pp-card pp-sharing" aria-busy="true">
        <p className="pp-muted">Loading partner sharing…</p>
      </div>
    );
  }
  if (sharing.state === 'error') {
    return (
      <section className="pp-card pp-sharing" aria-labelledby="pp-sharing-title">
        <p id="pp-sharing-title" className="pp-muted">
          Partner sharing (PMS)
        </p>
        <div className="pp-card__retry">
          <p className="pp-sharing__headline" role="alert">
            Status unavailable
          </p>
          <Button variant="link" onClick={sharing.reload}>
            Try again
          </Button>
        </div>
      </section>
    );
  }
  return (
    <section className="pp-card pp-sharing" aria-labelledby="pp-sharing-title">
      <p id="pp-sharing-title" className="pp-muted">
        Partner sharing (PMS)
      </p>
      <p className="pp-sharing__headline">
        {sharing.headline}
      </p>
      <p className="pp-muted">
        Your shared rooms show on partner platforms while this is active.
        {sharing.feeText && ` ${sharing.feeText}.`}
      </p>
      <a className="pp-sharing__link" href={manageHref}>
        Manage sharing
      </a>
    </section>
  );
}
