import { focusManager, QueryClient } from '@tanstack/react-query';

import { ApiFailure } from './failure';

const MAX_READ_RETRIES = 2;
const BASE_DELAY_MS = 1_000;
const MAX_BACKOFF_MS = 30_000;

// A request never sent and an unreadable answer have other kinds, and a caller's abort is not an
// ApiFailure, so none of them counts as transient.
function isTransient({ kind, status }: ApiFailure) {
  return (
    kind === 'network' ||
    kind === 'timeout' ||
    status === 408 ||
    status === 429 ||
    (status !== undefined && status >= 500)
  );
}

function retryRead(failureCount: number, error: Error) {
  return failureCount < MAX_READ_RETRIES && error instanceof ApiFailure && isTransient(error);
}

/** Exponential backoff, capped and jittered, but never shorter than the server's Retry-After. */
function readRetryDelay(failureCount: number, error: Error) {
  const backoff = Math.min(BASE_DELAY_MS * 2 ** failureCount, MAX_BACKOFF_MS);
  const jittered = backoff * (0.5 + Math.random() / 2);
  const retryAfterSeconds = error instanceof ApiFailure ? (error.retryAfterSeconds ?? 0) : 0;
  return Math.max(jittered, retryAfterSeconds * 1_000);
}

// TanStack Query listens only for visibilitychange, which a visible window that regains focus does
// not fire. A hidden page still counts as unfocused. A return to the tab can fire both events: for
// the second one, ordinary queries join the fetch already running, while `SessionGate` restarts the
// session read.
function listenForWindowFocus() {
  focusManager.setEventListener((onFocus) => {
    const listener = () => onFocus();
    window.addEventListener('visibilitychange', listener);
    window.addEventListener('focus', listener);
    return () => {
      window.removeEventListener('visibilitychange', listener);
      window.removeEventListener('focus', listener);
    };
  });
}

/** The server-state cache, with the retry rules every query and mutation starts from. */
export function createQueryClient() {
  listenForWindowFocus();
  return new QueryClient({
    defaultOptions: {
      queries: { retry: retryRead, retryDelay: readRetryDelay },
      // 'always' stops a save made offline from being held and sent later, on reconnect.
      mutations: { retry: false, networkMode: 'always' },
    },
  });
}
