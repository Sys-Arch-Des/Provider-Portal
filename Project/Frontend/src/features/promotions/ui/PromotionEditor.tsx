// Right-hand panel of the Promotions page (Figma "2.8 Promotions", frame "Draft"). Three forms of it:
//   new or draft  name, discount, the rooms to switch on at start, "Start promotion" and "Save as draft"
//   running       name and discount read-only; each room switch takes effect straight away
//   ended         a short summary
// discount-service gives rooms only to running packages, so a draft cannot keep its rooms: they are picked here
// and switched on when the promotion starts.
import { useEffect, useId, useRef, useState } from 'react';
import { Link } from 'react-router';
import { Button } from '../../../components/common/Button';
import { Status } from '../../../components/common/Status';
import { Switch } from '../../../components/common/Switch';
import { TextField } from '../../../components/common/TextField';
import { useToast } from '../../../components/common/Toast';
import { formatPercent, usePromotionForm } from '../headless/usePromotionForm';
import type { ActionResult, SaveRequest } from '../hooks/usePromotions';
import type { DiscountPackage, PromotionRoom, RoomPolicy } from '../types';
import { STATUS, formatDate, joinNames } from './promotionText';

export type EditorTarget = { kind: 'new' } | { kind: 'package'; pkg: DiscountPackage };

export interface PromotionEditorProps {
  target: EditorTarget;
  /** null when the rooms could not be loaded. */
  rooms: PromotionRoom[] | null;
  policies: RoomPolicy[];
  /** packageId -> name, to say which promotion a room uses now. */
  packageNames: ReadonlyMap<string, string>;
  onSave: (request: SaveRequest) => Promise<ActionResult>;
  onSetRoom: (packageId: string, roomId: string, on: boolean) => Promise<ActionResult>;
  onRetry: () => void;
  /** Move focus to the title when the panel opens, after the provider picked a promotion. */
  focusOnOpen?: boolean;
}

export function PromotionEditor(props: PromotionEditorProps) {
  const { target } = props;
  if (target.kind === 'new') return <DraftEditor {...props} pkg={null} />;
  switch (target.pkg.status) {
    case 'DRAFT':
      return <DraftEditor {...props} pkg={target.pkg} />;
    case 'ACTIVE':
      return <RunningEditor {...props} pkg={target.pkg} />;
    case 'CANCELLED':
      return <EndedSummary {...props} pkg={target.pkg} />;
  }
}

function useFocusOnOpen(focusOnOpen: boolean | undefined) {
  const ref = useRef<HTMLHeadingElement>(null);
  useEffect(() => {
    if (focusOnOpen) ref.current?.focus();
    // Only when the panel opens: the page gives each promotion its own panel (key).
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);
  return ref;
}

const RULE_NOTE = 'Rooms switch on when you start the promotion. A saved draft keeps only its name and discount.';

function DraftEditor({ pkg, rooms, policies, packageNames, onSave, onRetry, focusOnOpen }: PromotionEditorProps & { pkg: DiscountPackage | null }) {
  const titleId = useId();
  const titleRef = useFocusOnOpen(focusOnOpen);
  const form = usePromotionForm({ name: pkg?.name ?? '', discountPercent: pkg?.discountPercent ?? null, roomIds: [] });
  const [busy, setBusy] = useState<'start' | 'draft' | null>(null);

  async function submit(draft: boolean) {
    if (busy) return;
    const input = form.validate();
    if (!input) return;
    setBusy(draft ? 'draft' : 'start');
    try {
      await onSave({ packageId: pkg?.packageId, input, draft, roomIds: draft ? [] : [...form.roomIds] });
    } finally {
      setBusy(null);
    }
  }

  const picked = (rooms ?? []).filter((room) => form.roomIds.has(room.roomId));

  return (
    <form
      className="pr-editor"
      aria-labelledby={titleId}
      noValidate
      onSubmit={(event) => {
        event.preventDefault();
        void submit(false);
      }}
    >
      <h2 id={titleId} ref={titleRef} tabIndex={-1} className="pr-editor__title">
        {pkg ? pkg.name : 'New promotion'}
      </h2>
      <div className="pr-editor__fields">
        <TextField label="Name" value={form.name} onChange={form.setName} error={form.nameError} required />
        <TextField
          label="Discount for Premium members"
          value={form.percentText}
          onChange={form.setPercentText}
          error={form.percentError}
          inputMode="decimal"
          placeholder="10%"
          required
        />
      </div>
      <RoomSwitches
        rooms={rooms}
        policies={policies}
        packageNames={packageNames}
        packageId={pkg?.packageId ?? null}
        isOn={(roomId) => form.roomIds.has(roomId)}
        onToggle={(roomId, on) => form.toggleRoom(roomId, on)}
        note={RULE_NOTE}
        onRetry={onRetry}
      />
      <GuestPreview name={form.previewName} rooms={picked} />
      <div className="pr-editor__actions">
        {/* aria-disabled instead of Button's busy (which sets disabled), so focus stays on the button while saving. */}
        <Button type="submit" variant="primary" aria-busy={busy === 'start' || undefined} aria-disabled={busy !== null || undefined}>
          Start promotion
        </Button>
        <Button aria-busy={busy === 'draft' || undefined} aria-disabled={busy !== null || undefined} onClick={() => void submit(true)}>
          Save as draft
        </Button>
      </div>
    </form>
  );
}

function RunningEditor({ pkg, rooms, policies, packageNames, onSetRoom, onRetry, focusOnOpen }: PromotionEditorProps & { pkg: DiscountPackage }) {
  const titleId = useId();
  const titleRef = useFocusOnOpen(focusOnOpen);
  const toast = useToast();
  const [pendingRoom, setPendingRoom] = useState<string | null>(null);
  const uses = (roomId: string) => policies.some((p) => p.roomId === roomId && p.packageId === pkg.packageId);

  async function toggle(roomId: string, on: boolean) {
    setPendingRoom(roomId);
    try {
      const result = await onSetRoom(pkg.packageId, roomId, on);
      if (!result.ok) toast.show({ message: result.message, tone: 'danger' });
    } finally {
      setPendingRoom(null);
    }
  }

  return (
    <section className="pr-editor" aria-labelledby={titleId}>
      <div className="pr-editor__head">
        <h2 id={titleId} ref={titleRef} tabIndex={-1} className="pr-editor__title">
          {pkg.name}
        </h2>
        <Status tone={STATUS.ACTIVE.tone}>{STATUS.ACTIVE.label}</Status>
      </div>
      <div className="pr-editor__fields">
        <TextField label="Name" value={pkg.name} readOnly />
        <TextField label="Discount for Premium members" value={formatPercent(pkg.discountPercent)} readOnly />
      </div>
      <p className="pr-note">A running promotion keeps its name and discount. To change them, end it and start a new one.</p>
      <RoomSwitches
        rooms={rooms}
        policies={policies}
        packageNames={packageNames}
        packageId={pkg.packageId}
        isOn={uses}
        onToggle={(roomId, on) => void toggle(roomId, on)}
        pendingRoom={pendingRoom}
        note="Changes apply to new bookings straight away."
        onRetry={onRetry}
      />
      <GuestPreview name={pkg.name} rooms={(rooms ?? []).filter((room) => uses(room.roomId))} />
    </section>
  );
}

function EndedSummary({ pkg, focusOnOpen }: PromotionEditorProps & { pkg: DiscountPackage }) {
  const titleId = useId();
  const titleRef = useFocusOnOpen(focusOnOpen);
  return (
    <section className="pr-editor" aria-labelledby={titleId}>
      <div className="pr-editor__head">
        <h2 id={titleId} ref={titleRef} tabIndex={-1} className="pr-editor__title">
          {pkg.name}
        </h2>
        <Status tone={STATUS.CANCELLED.tone}>{STATUS.CANCELLED.label}</Status>
      </div>
      <p className="pr-editor__text">
        {formatPercent(pkg.discountPercent)} off for Premium members. Ended {formatDate(pkg.cancelledAt ?? pkg.updatedAt)}.
        New bookings no longer get it; stays already booked with it keep the price they were quoted.
      </p>
    </section>
  );
}

interface RoomSwitchesProps {
  rooms: PromotionRoom[] | null;
  policies: RoomPolicy[];
  packageNames: ReadonlyMap<string, string>;
  /** The promotion in the editor; null for a new one. */
  packageId: string | null;
  isOn: (roomId: string) => boolean;
  onToggle: (roomId: string, on: boolean) => void;
  pendingRoom?: string | null;
  note: string;
  onRetry: () => void;
}

function RoomSwitches({ rooms, policies, packageNames, packageId, isOn, onToggle, pendingRoom, note, onRetry }: RoomSwitchesProps) {
  const baseId = useId();
  const label = <span className="pr-rooms__label">Rooms that use it · one promotion per room</span>;

  if (rooms === null) {
    return (
      <div className="pr-rooms">
        {label}
        <p className="pr-note" role="alert">
          We could not load your rooms, so they cannot be switched on here.{' '}
          <Button variant="link" onClick={onRetry}>
            Try again
          </Button>
        </p>
      </div>
    );
  }
  if (rooms.length === 0) {
    return (
      <div className="pr-rooms">
        {label}
        <p className="pr-note">
          You have no rooms yet. <Link to="/rooms/new">Add a room</Link> to give it a promotion.
        </p>
      </div>
    );
  }

  const showProperty = new Set(rooms.map((room) => room.propertyName)).size > 1;
  const noteId = `${baseId}-note`;
  return (
    <fieldset className="pr-rooms" aria-describedby={noteId}>
      <legend className="pr-rooms__label">Rooms that use it · one promotion per room</legend>
      <ul className="pr-rooms__list">
        {rooms.map((room) => {
          const nameId = `${baseId}-${room.roomId}`;
          const metaId = `${nameId}-meta`;
          const current = policies.find((p) => p.roomId === room.roomId);
          const other = current && current.packageId !== packageId ? packageNames.get(current.packageId) : undefined;
          const meta = [showProperty && room.propertyName, other && `Uses “${other}” now`].filter(Boolean).join(' · ');
          return (
            <li key={room.roomId} className="pr-room">
              <span className="pr-room__about">
                <span id={nameId} className="pr-room__name">
                  {room.name}
                </span>
                {meta && (
                  <span id={metaId} className="pr-room__meta">
                    {meta}
                  </span>
                )}
              </span>
              <Switch
                checked={isOn(room.roomId)}
                onChange={(on) => onToggle(room.roomId, on)}
                busy={pendingRoom === room.roomId}
                disabled={Boolean(pendingRoom) && pendingRoom !== room.roomId}
                aria-labelledby={nameId}
                aria-describedby={meta ? metaId : undefined}
              />
            </li>
          );
        })}
      </ul>
      <p id={noteId} className="pr-note">
        {note}
      </p>
    </fieldset>
  );
}

function GuestPreview({ name, rooms }: { name: string; rooms: PromotionRoom[] }) {
  return (
    <p className="pr-preview">
      <span className="pr-preview__label">Guests see:</span> <strong>{name || 'your promotion'}</strong>{' '}
      {rooms.length > 0 ? `with Premium, on ${joinNames(rooms.map((room) => room.name))}` : 'with Premium, once a room uses it'}
    </p>
  );
}
