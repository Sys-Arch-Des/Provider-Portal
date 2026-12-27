// Words and formats for the Promotions page (2.8). Kept apart from the components so tests can check them alone.
import type { StatusTone } from '../../../components/common/Status';
import type { DiscountPackage, PackageStatus } from '../types';

export const STATUS: Record<PackageStatus, { label: string; tone: StatusTone }> = {
  ACTIVE: { label: 'Running', tone: 'ok' },
  DRAFT: { label: 'Draft', tone: 'field' },
  CANCELLED: { label: 'Ended', tone: 'field' },
};

/** "1 Dec 2026", in the browser's time zone. */
export const formatDate = (timestamp: string) =>
  new Date(timestamp).toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric' });

export const plural = (n: number, one: string, many: string) => `${n} ${n === 1 ? one : many}`;

/** ["A"] -> "A", ["A", "B"] -> "A and B", ["A", "B", "C"] -> "A, B and C". */
export function joinNames(names: readonly string[]): string {
  if (names.length <= 1) return names[0] ?? '';
  return `${names.slice(0, -1).join(', ')} and ${names[names.length - 1]}`;
}

/** The second line of a promotion card (Figma "Style E/Promotion card" 4:141). */
export function summaryLine(pkg: DiscountPackage, roomCount: number): string {
  switch (pkg.status) {
    case 'ACTIVE':
      // Only drafts can be edited, so a running package's updatedAt is the moment it started.
      return `Premium members · since ${formatDate(pkg.updatedAt)} · ${plural(roomCount, 'room type', 'room types')}`;
    case 'DRAFT':
      return 'Premium members · not started';
    case 'CANCELLED':
      return `Ended ${formatDate(pkg.cancelledAt ?? pkg.updatedAt)}`;
  }
}
