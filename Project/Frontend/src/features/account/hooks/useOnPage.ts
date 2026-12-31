import { useEffect, useRef } from 'react';

/** For an answer that can arrive late: `current` is false once the component that asked has left the page. */
export function useOnPage() {
  const onPage = useRef(false);
  useEffect(() => {
    onPage.current = true;
    return () => { onPage.current = false; };
  }, []);
  return onPage;
}
