// Headless lazy loading (FE-U01): asks for the next page when the end of a list comes near the screen. No markup.
//
//   const endRef = useInfiniteList({ enabled: hasMore && !loading && !failed, onMore: loadMore });
//   <div ref={endRef}><Button onClick={loadMore}>Show more</Button></div>
//
// Keep a button at the end: it works without scrolling, and it is the way to try again after a failure.
import { useEffect, useRef, type RefObject } from 'react';

export interface UseInfiniteListOptions {
  /** False while a page loads, after a failure and on the last page. */
  enabled: boolean;
  onMore: () => void;
  /** How far below the screen the end may be when the next page is asked for. */
  margin?: string;
}

export function useInfiniteList<E extends HTMLElement = HTMLDivElement>({ enabled, onMore, margin = '200px' }: UseInfiniteListOptions): RefObject<E | null> {
  const endRef = useRef<E>(null);
  const latest = useRef(onMore);
  useEffect(() => {
    latest.current = onMore;
  });

  // Turning on again after a page starts a new observer, which reports at once. So a page that is too short to fill the
  // screen is followed by the next one.
  useEffect(() => {
    const end = endRef.current;
    if (!enabled || !end || typeof IntersectionObserver === 'undefined') return;
    const observer = new IntersectionObserver(
      (entries) => {
        if (!entries.some((e) => e.isIntersecting)) return;
        observer.disconnect(); // one request per page
        latest.current();
      },
      { rootMargin: `0px 0px ${margin} 0px` },
    );
    observer.observe(end);
    return () => observer.disconnect();
  }, [enabled, margin]);

  return endRef;
}
