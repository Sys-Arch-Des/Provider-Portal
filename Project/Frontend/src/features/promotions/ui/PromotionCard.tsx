// One promotion in the list (Figma "Style E/Promotion card" 4:141): name, status, one summary line.
// The whole card is a button that opens the promotion in the editor; the open one is marked as current.
import { Status } from '../../../components/common/Status';
import type { DiscountPackage } from '../types';
import { STATUS, summaryLine } from './promotionText';

export interface PromotionCardProps {
  pkg: DiscountPackage;
  /** Rooms that use this package now. */
  roomCount: number;
  selected: boolean;
  onSelect: () => void;
}

export function PromotionCard({ pkg, roomCount, selected, onSelect }: PromotionCardProps) {
  const status = STATUS[pkg.status];
  return (
    <button
      type="button"
      className={['pr-card', selected && 'pr-card--selected'].filter(Boolean).join(' ')}
      aria-current={selected || undefined}
      data-package-id={pkg.packageId}
      onClick={onSelect}
    >
      <span className="pr-card__head">
        <span className="pr-card__name">{pkg.name}</span>
        <Status tone={status.tone}>{status.label}</Status>
      </span>
      <span className="pr-card__meta">{summaryLine(pkg, roomCount)}</span>
    </button>
  );
}
