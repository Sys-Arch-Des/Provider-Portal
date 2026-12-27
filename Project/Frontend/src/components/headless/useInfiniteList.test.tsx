import { act, render } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { useInfiniteList } from './useInfiniteList';

class FakeObserver {
  static all: FakeObserver[] = [];
  watching = false;
  readonly report: (entries: { isIntersecting: boolean }[]) => void;
  constructor(report: (entries: { isIntersecting: boolean }[]) => void) {
    this.report = report;
    FakeObserver.all.push(this);
  }
  observe() {
    this.watching = true;
  }
  disconnect() {
    this.watching = false;
  }
}

const scrollToEnd = (isIntersecting = true) =>
  act(() => FakeObserver.all.filter((o) => o.watching).forEach((o) => o.report([{ isIntersecting }])));

function List({ enabled, onMore }: { enabled: boolean; onMore: () => void }) {
  return <div ref={useInfiniteList({ enabled, onMore })} />;
}

describe('useInfiniteList', () => {
  beforeEach(() => {
    FakeObserver.all = [];
    vi.stubGlobal('IntersectionObserver', FakeObserver);
  });
  afterEach(() => vi.unstubAllGlobals());

  it('asks once when the end comes near, and again after the next page', () => {
    const onMore = vi.fn();
    const { rerender } = render(<List enabled onMore={onMore} />);
    scrollToEnd(false);
    expect(onMore).not.toHaveBeenCalled();

    scrollToEnd();
    scrollToEnd();
    expect(onMore).toHaveBeenCalledTimes(1);

    rerender(<List enabled={false} onMore={onMore} />);
    rerender(<List enabled onMore={onMore} />);
    scrollToEnd();
    expect(onMore).toHaveBeenCalledTimes(2);
  });

  it('does not ask while it is off, or after the list is gone', () => {
    const onMore = vi.fn();
    const { rerender, unmount } = render(<List enabled={false} onMore={onMore} />);
    scrollToEnd();
    rerender(<List enabled onMore={onMore} />);
    unmount();
    scrollToEnd();
    expect(onMore).not.toHaveBeenCalled();
  });

  it('calls the newest onMore', () => {
    const [older, newer] = [vi.fn(), vi.fn()];
    const { rerender } = render(<List enabled onMore={older} />);
    rerender(<List enabled onMore={newer} />);
    scrollToEnd();
    expect(older).not.toHaveBeenCalled();
    expect(newer).toHaveBeenCalledTimes(1);
  });
});
