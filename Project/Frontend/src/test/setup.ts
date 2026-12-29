// Runs before every test file (see `test.setupFiles` in vite.config.ts).
import { cleanup } from '@testing-library/react';
import { afterEach } from 'vitest';

// Unmount whatever a test rendered so tests don't see each other's DOM.
afterEach(() => cleanup());

// jsdom doesn't implement scrolling; ScrollRestoration (app/AppLayout) calls it on every navigation.
window.scrollTo = () => {};

// jsdom has no media queries either. Tests see a wide screen unless they stub this.
window.matchMedia = (query) =>
  ({ matches: false, media: query, addEventListener: () => {}, removeEventListener: () => {} }) as unknown as MediaQueryList;
