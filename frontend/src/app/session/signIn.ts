// Visible ASCII with one leading slash and no backslash.
const localRoutePattern = /^\/(?!\/)[!-[\]-~]*$/;

/** The value as a route of this app that the backend accepts as `returnTo`, or `undefined`. */
export function localRoute(value: string | null) {
  return value && value.length <= 512 && localRoutePattern.test(value) ? value : undefined;
}

/** The sign-in screen, keeping the route that was asked for in its own address. */
export function signInRoute({ pathname, search }: { pathname: string; search: string }) {
  return `/sign-in-required?${new URLSearchParams({ returnTo: pathname + search })}`;
}

/** The backend address that starts sign-in. */
export function signInHref(returnTo: string | undefined) {
  return returnTo ? `/auth/login?${new URLSearchParams({ returnTo })}` : '/auth/login';
}
