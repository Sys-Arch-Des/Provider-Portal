// Form state for one promotion in the editor (SRS 2.8): its name, its discount and the rooms picked for it.
// Behaviour only; PromotionEditor renders it. Errors show once the provider has tried to save, so an empty
// new form does not open full of red.
import { useCallback, useMemo, useState } from 'react';
import type { PackageInput } from '../types';

/** discount-service's limit (PackageRequest: @Size(max = 100)). The percent rule is in parsePercent. */
export const NAME_MAX_LENGTH = 100;
/** Highest discount (D23 in the PP contract, agreed with CP): 90 %, so a quote never totals 0. */
export const MAX_PERCENT = 90;

export interface PromotionFormInitial {
  name: string;
  /** null for a new promotion. */
  discountPercent: number | null;
  roomIds: readonly string[];
}

/** "15", "15%", " 12.5 % " -> 15, 15, 12.5. Anything outside (0, 90] or with more than two decimals -> null. */
export function parsePercent(text: string): number | null {
  const plain = text.replace(/\s+/g, '').replace(/%$/, '');
  if (!/^\d{1,3}(\.\d{1,2})?$/.test(plain)) return null;
  const value = Number(plain);
  return value > 0 && value <= MAX_PERCENT ? value : null;
}

/** 15 -> "15%", 12.5 -> "12.5%". */
export const formatPercent = (value: number) => `${value}%`;

export function usePromotionForm(initial: PromotionFormInitial) {
  const [name, setName] = useState(initial.name);
  const [percentText, setPercentText] = useState(
    initial.discountPercent === null ? '' : formatPercent(initial.discountPercent),
  );
  const [roomIds, setRoomIds] = useState<ReadonlySet<string>>(() => new Set(initial.roomIds));
  const [triedToSave, setTriedToSave] = useState(false);

  const trimmedName = name.trim();
  const percent = parsePercent(percentText);

  const nameError = !trimmedName
    ? 'Enter a name guests will see, for example "10% off every night".'
    : trimmedName.length > NAME_MAX_LENGTH
      ? `Use ${NAME_MAX_LENGTH} characters or fewer.`
      : null;
  const percentError =
    percent !== null
      ? null
      : percentText.trim() === ''
        ? 'Enter the discount, for example 10%.'
        : `Use a number above 0 and up to ${MAX_PERCENT}, with at most two decimals.`;

  const toggleRoom = useCallback((roomId: string, on: boolean) => {
    setRoomIds((current) => {
      const next = new Set(current);
      if (on) next.add(roomId);
      else next.delete(roomId);
      return next;
    });
  }, []);

  /** Shows the errors and returns the request body, or null when something is missing. */
  const validate = useCallback((): PackageInput | null => {
    setTriedToSave(true);
    if (nameError || percentError || percent === null) return null;
    return { name: trimmedName, discountPercent: percent };
  }, [nameError, percentError, percent, trimmedName]);

  return useMemo(
    () => ({
      name,
      setName,
      percentText,
      setPercentText,
      roomIds,
      toggleRoom,
      validate,
      /** Errors to show: none until the first save attempt. */
      nameError: triedToSave ? nameError : null,
      percentError: triedToSave ? percentError : null,
      /** The name as guests would see it, for the preview line. */
      previewName: trimmedName,
    }),
    [name, percentText, roomIds, toggleRoom, validate, triedToSave, nameError, percentError, trimmedName],
  );
}
