import { vi } from 'vitest';

// jsdom has no layout, so width queries are answered from a pretend window width that never
// changes. Undo with vi.unstubAllGlobals().
export function stubWindowWidth(width: number) {
  vi.stubGlobal('matchMedia', (query: string) => ({
    matches: width >= Number(/min-width:\s*([\d.]+)px/.exec(query)?.[1] ?? Infinity),
    media: query,
    addEventListener: () => {},
    removeEventListener: () => {},
  }));
}
