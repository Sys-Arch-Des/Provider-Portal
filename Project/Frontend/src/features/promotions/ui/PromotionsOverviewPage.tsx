// Page for SRS 2.8 "Discounts" (Figma "2.8 Promotions", "2.8 End a promotion", "2.8 No promotions yet" and the
// "M · 2.8" phone frames): the provider's promotions on the left, the open one on the right (under the list on
// phones). Data and actions come from usePromotions; the page adds the end dialog and the toasts.
import { useEffect, useRef, useState } from 'react';
import { Button } from '../../../components/common/Button';
import { ConfirmDialog } from '../../../components/common/ConfirmDialog';
import { EmptyState } from '../../../components/common/EmptyState';
import { PageHeading } from '../../../components/common/PageHeading';
import { useToast } from '../../../components/common/Toast';
import { useConfirmDialog } from '../../../components/headless/useConfirmDialog';
import { usePromotions, type SaveRequest } from '../hooks/usePromotions';
import type { DiscountPackage } from '../types';
import { PromotionCard } from './PromotionCard';
import { PromotionEditor, type EditorTarget } from './PromotionEditor';
import '../../../components/common/ui.css';
import './promotions.css';

const LEDE = 'Offers for Premium members. Bookings already made keep the price they were quoted.';

type Selection = { kind: 'new' } | { kind: 'package'; packageId: string } | null;

/** With nothing picked yet, open the first draft (as in the design), else the first running promotion. */
function firstToOpen(packages: DiscountPackage[]): DiscountPackage | undefined {
  return packages.find((p) => p.status === 'DRAFT') ?? packages.find((p) => p.status === 'ACTIVE');
}

export function PromotionsOverviewPage() {
  const promotions = usePromotions();
  const toast = useToast();
  const dialog = useConfirmDialog();
  const [selection, setSelection] = useState<Selection>(null);
  // Focus moves into the editor only after the provider picks something, never on the first load.
  const [picked, setPicked] = useState(false);
  const [endingId, setEndingId] = useState<string | null>(null);
  // After an end, the End button is gone; focus moves to the promotion's card instead of being lost.
  const focusCardId = useRef<string | null>(null);
  const listRef = useRef<HTMLUListElement>(null);

  const ready = promotions.status === 'ready' ? promotions : null;
  // The list itself, not the hook's result object (a new one each render): the effect runs only when the list changes.
  const loadedPackages = ready?.packages ?? null;

  useEffect(() => {
    const id = focusCardId.current;
    if (!id || !listRef.current) return;
    const cards = listRef.current.querySelectorAll<HTMLElement>('[data-package-id]');
    const cardButton = Array.from(cards).find((el) => el.dataset.packageId === id);
    if (!cardButton) return;
    focusCardId.current = null;
    cardButton.focus();
  }, [loadedPackages]);
  const packages = ready?.packages ?? [];

  let target: EditorTarget | null = null;
  if (selection?.kind === 'new') target = { kind: 'new' };
  else {
    const chosen = selection ? packages.find((p) => p.packageId === selection.packageId) : undefined;
    const pkg = chosen ?? firstToOpen(packages);
    if (pkg) target = { kind: 'package', pkg };
  }
  const openId = target?.kind === 'package' ? target.pkg.packageId : null;

  function pick(next: Selection) {
    setPicked(true);
    setSelection(next);
  }

  async function save(request: SaveRequest) {
    const result = await promotions.save(request);
    if (!result.ok) {
      toast.show({ message: result.message, tone: 'danger' });
      return result;
    }
    pick({ kind: 'package', packageId: result.packageId });
    const name = request.input.name;
    toast.show({ message: request.draft ? `“${name}” is saved as a draft.` : `“${name}” is running.`, tone: 'ok' });
    if (result.warning) toast.show({ message: result.warning, tone: 'danger', durationMs: 0 });
    return result;
  }

  async function end(pkg: DiscountPackage) {
    if (endingId) return;
    const answer = await dialog.confirm({
      title: `End “${pkg.name}”?`,
      message: 'New bookings stop getting the discount straight away. Stays already booked with it keep the price they paid.',
      confirmLabel: 'End promotion',
      cancelLabel: 'Keep it running',
      tone: 'danger',
    });
    if (!answer.confirmed) return;
    setEndingId(pkg.packageId);
    const result = await promotions.end(pkg.packageId);
    setEndingId(null);
    if (result.ok) focusCardId.current = pkg.packageId;
    toast.show(
      result.ok ? { message: `“${pkg.name}” has ended.`, tone: 'ok' } : { message: result.message, tone: 'danger' },
    );
  }

  const isEmpty = ready !== null && packages.length === 0 && selection?.kind !== 'new';

  return (
    <section className="ui-page pr-page" aria-busy={promotions.status === 'loading'}>
      {isEmpty ? (
        <>
          <PageHeading title="Promotions" />
          <EmptyState
            title="No promotions yet"
            text="Create a percentage discount for Premium members and choose which rooms use it. Each room can use one promotion at a time."
            action={<Button onClick={() => pick({ kind: 'new' })}>New promotion</Button>}
          />
        </>
      ) : (
        <div className="pr-layout">
          <div className="pr-side">
            <PageHeading title="Promotions" lede={LEDE} />
            {promotions.status === 'loading' && <p className="pr-message">Loading promotions…</p>}
            {promotions.status === 'error' && (
              <div className="pr-message">
                <p role="alert">We could not load your promotions.</p>
                <Button onClick={promotions.reload}>Try again</Button>
              </div>
            )}
            {ready && (
              <>
                {packages.length > 0 && (
                  <ul ref={listRef} className="pr-list" aria-label="Your promotions">
                    {packages.map((pkg) => (
                      <li key={pkg.packageId} className="pr-list__item">
                        <PromotionCard
                          pkg={pkg}
                          roomCount={ready.policies.filter((p) => p.packageId === pkg.packageId).length}
                          selected={pkg.packageId === openId}
                          onSelect={() => pick({ kind: 'package', packageId: pkg.packageId })}
                        />
                        {pkg.status === 'ACTIVE' && (
                          <Button
                            className="pr-end"
                            aria-busy={endingId === pkg.packageId || undefined}
                            aria-disabled={endingId !== null || undefined}
                            aria-label={`End promotion “${pkg.name}”`}
                            onClick={() => void end(pkg)}
                          >
                            End promotion
                          </Button>
                        )}
                      </li>
                    ))}
                  </ul>
                )}
                {selection?.kind !== 'new' && (
                  <Button className="pr-new" onClick={() => pick({ kind: 'new' })}>
                    New promotion
                  </Button>
                )}
              </>
            )}
          </div>
          {ready && target && (
            <div className="pr-main">
              <PromotionEditor
                key={target.kind === 'new' ? 'new' : `${target.pkg.packageId}:${target.pkg.status}`}
                target={target}
                rooms={ready.rooms}
                policies={ready.policies}
                packageNames={new Map(packages.map((p) => [p.packageId, p.name]))}
                onSave={save}
                onSetRoom={promotions.setRoom}
                onRetry={promotions.reload}
                focusOnOpen={picked}
              />
            </div>
          )}
        </div>
      )}
      <ConfirmDialog dialog={dialog} />
    </section>
  );
}
