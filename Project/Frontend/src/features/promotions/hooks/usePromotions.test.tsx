import type { ReactNode } from 'react';
import { act, renderHook, waitFor } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { DiscountServiceProvider } from '../services/DiscountServiceContext';
import { DiscountError, type DiscountService } from '../services/discountService';
import type { RoomPolicy } from '../types';
import { createMockDiscountService } from '../services/discountService.mock';
import { messageFor, usePromotions } from './usePromotions';

function renderPromotions(overrides: Partial<DiscountService> = {}, base = createMockDiscountService({ latencyMs: 0 })) {
  const service: DiscountService = { ...base, ...overrides };
  const wrapper = ({ children }: { children: ReactNode }) => (
    <DiscountServiceProvider service={service}>{children}</DiscountServiceProvider>
  );
  return { result: renderHook(() => usePromotions(), { wrapper }).result };
}

async function ready(result: ReturnType<typeof renderPromotions>['result']) {
  await waitFor(() => expect(result.current.status).toBe('ready'));
  if (result.current.status !== 'ready') throw new Error('not ready');
  return result.current;
}

describe('usePromotions', () => {
  it('lists running, then drafts, then ended promotions', async () => {
    const { result } = renderPromotions();
    expect(result.current.status).toBe('loading');
    const { packages, policies, rooms } = await ready(result);
    expect(packages.map((p) => [p.name, p.status])).toEqual([
      ['10% off every night', 'ACTIVE'],
      ['15% off long stays', 'DRAFT'],
      ['8% off early season', 'CANCELLED'],
    ]);
    expect(policies).toHaveLength(2);
    expect(rooms?.map((r) => r.name)).toEqual(['Deluxe Double', 'River View Double', 'Garden Twin']);
  });

  it('still shows the promotions when the rooms cannot be loaded', async () => {
    const { result } = renderPromotions({ listRooms: () => Promise.reject(new Error('room-service down')) });
    const { packages, rooms } = await ready(result);
    expect(packages).toHaveLength(3);
    expect(rooms).toBeNull();
  });

  it('shows the error state when the packages cannot be loaded, and recovers on reload', async () => {
    let fail = true;
    const base = createMockDiscountService({ latencyMs: 0 });
    const { result } = renderPromotions({
      listPackages: () => (fail ? Promise.reject(new Error('down')) : base.listPackages()),
    });
    await waitFor(() => expect(result.current.status).toBe('error'));
    fail = false;
    act(() => result.current.reload());
    await ready(result);
  });

  it('saves the edits, starts the draft and then gives it the chosen rooms', async () => {
    const order: string[] = [];
    const base = createMockDiscountService({ latencyMs: 0 });
    const { result } = renderPromotions({
      updateDraft: (...args) => (order.push('updateDraft'), base.updateDraft(...args)),
      startPackage: (...args) => (order.push('startPackage'), base.startPackage(...args)),
      assignPackage: (...args) => (order.push(`assignPackage:${args[0]}`), base.assignPackage(...args)),
      listPackages: base.listPackages,
      listRoomPolicies: base.listRoomPolicies,
    });
    await ready(result);
    let outcome: unknown;
    await act(async () => {
      outcome = await result.current.save({
        packageId: 'long-stays',
        input: { name: '15% off long stays', discountPercent: 15 },
        draft: false,
        roomIds: ['garden-twin'],
      });
    });
    expect(outcome).toEqual({ ok: true, packageId: 'long-stays', warning: undefined });
    expect(order).toEqual(['updateDraft', 'startPackage', 'assignPackage:garden-twin']);
    const state = await ready(result);
    expect(state.packages.find((p) => p.packageId === 'long-stays')?.status).toBe('ACTIVE');
    expect(state.policies).toContainEqual(expect.objectContaining({ roomId: 'garden-twin', packageId: 'long-stays' }));
  });

  it('keeps the start when a room fails, and says which part did not work', async () => {
    const { result } = renderPromotions({
      assignPackage: () => Promise.reject(new DiscountError('FORBIDDEN', 'This room belongs to another provider', 403)),
    });
    await ready(result);
    let outcome: unknown;
    await act(async () => {
      outcome = await result.current.save({ input: { name: 'Early bird', discountPercent: 5 }, draft: false, roomIds: ['deluxe-double', 'garden-twin'] });
    });
    expect(outcome).toMatchObject({ ok: true, warning: '2 rooms could not be given this promotion. Switch them on again below.' });
    const { packages } = await ready(result);
    expect(packages.find((p) => p.name === 'Early bird')?.status).toBe('ACTIVE');
  });

  it('saves a draft without touching any room', async () => {
    const assign = vi.fn();
    const { result } = renderPromotions({ assignPackage: assign });
    await ready(result);
    await act(async () => {
      await result.current.save({ input: { name: 'Later', discountPercent: 7 }, draft: true, roomIds: ['deluxe-double'] });
    });
    expect(assign).not.toHaveBeenCalled();
    const { packages } = await ready(result);
    expect(packages.find((p) => p.name === 'Later')?.status).toBe('DRAFT');
  });

  it('ends a running promotion and takes it off its rooms', async () => {
    const { result } = renderPromotions();
    await ready(result);
    await act(async () => {
      await result.current.end('every-night');
    });
    const { packages, policies } = await ready(result);
    expect(packages.find((p) => p.packageId === 'every-night')?.status).toBe('CANCELLED');
    expect(policies).toEqual([]);
  });

  it('switches one room on and off for a running promotion', async () => {
    const { result } = renderPromotions();
    await ready(result);
    await act(async () => {
      await result.current.setRoom('every-night', 'garden-twin', true);
    });
    expect((await ready(result)).policies.map((p) => p.roomId)).toContain('garden-twin');
    await act(async () => {
      await result.current.setRoom('every-night', 'garden-twin', false);
    });
    expect((await ready(result)).policies.map((p) => p.roomId)).not.toContain('garden-twin');
  });

  it('turns a refused action into a sentence and refreshes the list', async () => {
    const { result } = renderPromotions();
    await ready(result);
    let outcome: unknown;
    await act(async () => {
      outcome = await result.current.end('long-stays'); // a draft cannot be ended
    });
    expect(outcome).toEqual({ ok: false, message: messageFor(new DiscountError('PACKAGE_NOT_ACTIVE', '')) });
  });

  it('says so when the room was archived while the page was open', async () => {
    const { result } = renderPromotions({
      assignPackage: () => Promise.reject(new DiscountError('ROOM_ARCHIVED', 'An archived room can\'t get a package', 409)),
    });
    await ready(result);
    let outcome: unknown;
    await act(async () => {
      outcome = await result.current.setRoom('every-night', 'garden-twin', true);
    });
    expect(outcome).toEqual({ ok: false, message: "This room is archived, so it can't get a promotion. The list is up to date again." });
  });
});

describe('usePromotions refreshes', () => {
  it('shows what changed elsewhere after a refused action', async () => {
    const base = createMockDiscountService({ latencyMs: 0 });
    const { result } = renderPromotions({}, base);
    await ready(result);
    await base.startPackage('long-stays'); // started in another tab

    let outcome: unknown;
    await act(async () => {
      outcome = await result.current.save({
        packageId: 'long-stays',
        input: { name: '15% off long stays', discountPercent: 15 },
        draft: true,
        roomIds: [],
      });
    });
    expect(outcome).toEqual({ ok: false, message: messageFor(new DiscountError('PACKAGE_NOT_DRAFT', '')) });
    const { packages } = await ready(result);
    expect(packages.find((p) => p.packageId === 'long-stays')?.status).toBe('ACTIVE');
  });

  it('keeps the newest data when two refreshes answer out of order', async () => {
    const base = createMockDiscountService({ latencyMs: 0 });
    const held: { resolve: (policies: RoomPolicy[]) => void; snapshot: Promise<RoomPolicy[]> }[] = [];
    let hold = false;
    const { result } = renderPromotions(
      {
        listRoomPolicies: (signal) => {
          if (!hold) return base.listRoomPolicies(signal);
          // Take a snapshot now, answer later, in the order the test chooses.
          const snapshot = base.listRoomPolicies(signal);
          return new Promise((resolve) => held.push({ resolve, snapshot }));
        },
      },
      base,
    );
    await ready(result);
    hold = true;

    let first!: Promise<unknown>;
    let second!: Promise<unknown>;
    act(() => {
      first = result.current.setRoom('every-night', 'garden-twin', true);
    });
    await waitFor(() => expect(held).toHaveLength(1));
    act(() => {
      second = result.current.setRoom('every-night', 'garden-twin', false);
    });
    await waitFor(() => expect(held).toHaveLength(2));

    // The newer refresh (garden-twin off) answers first, the older one (garden-twin on) last.
    await act(async () => {
      held[1].resolve(await held[1].snapshot);
      held[0].resolve(await held[0].snapshot);
      await Promise.all([first, second]);
    });
    const { policies } = await ready(result);
    expect(policies.map((p) => p.roomId)).not.toContain('garden-twin');
  });
});

describe('messageFor', () => {
  it('has a sentence for each known code and a fallback', () => {
    expect(messageFor(new DiscountError('PACKAGE_NOT_DRAFT', ''))).toMatch(/already started/);
    expect(messageFor(new DiscountError('VALIDATION_ERROR', ''))).toMatch(/Check the name and the discount/);
    expect(messageFor(new DiscountError('ROOM_ARCHIVED', ''))).toMatch(/archived/);
    expect(messageFor(new Error('offline'))).toMatch(/Check your connection/);
  });
});
