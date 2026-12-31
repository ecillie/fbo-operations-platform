import { useEffect, useRef, type RefObject } from 'react';
import { useLocation } from 'react-router';

// A page's focusable heading, or the main content when it has none.
export function focusPage(main: HTMLElement | null) {
  (main?.querySelector<HTMLElement>('h1[tabindex]') ?? main)?.focus();
}

export function useFocusOnRouteChange(mainRef: RefObject<HTMLElement | null>) {
  const { pathname } = useLocation();
  const focusedPathname = useRef(pathname);

  // Only a change of page moves focus: on first load the skip link has to stay first.
  useEffect(() => {
    if (focusedPathname.current !== pathname) {
      focusedPathname.current = pathname;
      focusPage(mainRef.current);
    }
  }, [pathname, mainRef]);
}
