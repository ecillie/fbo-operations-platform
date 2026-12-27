import { type QueryClient, queryOptions } from '@tanstack/react-query';
import { createContext, useContext } from 'react';

import {
  type ApiClient,
  ApiFailure,
  createApiClient,
  type Schemas,
  unwrapEnvelope,
} from '../../api';

/** Who is signed in, as the app may use it. The CSRF token stays with the API client. */
export type SignedInSession = { status: 'signed-in' } & Pick<
  Schemas['Session'],
  'workerId' | 'role' | 'capabilities'
>;

/**
 * Nobody is signed in. `byChoice` is set when the worker signed out on this page, and `ended` when
 * the page lost its session otherwise.
 */
export type SignedOutSession = { status: 'signed-out'; ended?: boolean; byChoice?: boolean };

export type SessionState =
  | { status: 'loading' }
  | SignedInSession
  | SignedOutSession
  | { status: 'unavailable'; requestId?: string };

/** The key of the session in the query cache. Its data is `null` when nobody is signed in. */
export const sessionQueryKey = ['session'] as const;

/** Reads the session again. A read already running is joined, not restarted. */
export function refreshSession(queryClient: QueryClient) {
  return queryClient.invalidateQueries({ queryKey: sessionQueryKey }, { cancelRefetch: false });
}

async function isStaleCsrfToken(response: Response) {
  if (response.status !== 403) {
    return false;
  }
  // Must not throw: the client's own handling of the response would then never run.
  const body = (await response
    .clone()
    .json()
    .catch(() => undefined)) as { error?: { code?: unknown } } | undefined;
  return body?.error?.code === 'CSRF_TOKEN_INVALID';
}

/**
 * The API client of the app: its session facts come from the query cache. A request refused for a
 * stale CSRF token reads the session again and is not sent again. `onStaleToken` is called with
 * `false` when that read starts and with `true` when it is over.
 */
export function createSessionApiClient(
  queryClient: QueryClient,
  onStaleToken?: (reread: boolean) => void,
) {
  const api = createApiClient({
    session: {
      getCsrfToken: () =>
        queryClient.getQueryData<Schemas['Session'] | null>(sessionQueryKey)?.csrfToken,
      // Also called for the session read's own 401, which must not restart itself without end.
      onUnauthorized: () => void refreshSession(queryClient),
    },
  });
  api.use({
    async onResponse({ response, schemaPath }) {
      if (await isStaleCsrfToken(response)) {
        // Signing out saves nothing and reports its own failure.
        const report = schemaPath === '/auth/logout' ? undefined : onStaleToken;
        report?.(false);
        // Not joined to a running read, which may have started before the token changed. Not
        // awaited, so that the request's time limit does not run over it.
        void queryClient.refetchQueries({ queryKey: sessionQueryKey }).then(() => report?.(true));
      }
    },
  });
  return api;
}

async function readSession(api: ApiClient, signal: AbortSignal) {
  try {
    const result = await api.GET('/api/v1/session', { signal });
    return unwrapEnvelope(result, { unsafe: false });
  } catch (error) {
    if (error instanceof ApiFailure && error.kind === 'unauthenticated') {
      return null;
    }
    throw error;
  }
}

export function sessionQuery(api: ApiClient, queryClient: QueryClient) {
  return queryOptions({
    queryKey: sessionQueryKey,
    queryFn: async ({ signal }) => {
      const session = await readSession(api, signal);
      // A parallel request can rotate the cookie this read carried, so a signed-in session is read
      // once more before it counts as lost.
      if (session === null && queryClient.getQueryData(sessionQueryKey)) {
        return readSession(api, signal);
      }
      return session;
    },
    // 'always' lets a read made offline fail, where it would otherwise wait with no answer.
    networkMode: 'always',
  });
}

export interface SessionContextValue {
  session: SignedInSession | SignedOutSession;
  api: ApiClient;
  refresh: () => Promise<void>;
  /** Ends the session on the server. Rejects, still signed in, when the server does not confirm. */
  signOut: () => Promise<void>;
}

export const SessionContext = createContext<SessionContextValue | undefined>(undefined);

/** The session, the API client, and the refresh action, for anything below SessionGate. */
export function useSession() {
  const value = useContext(SessionContext);
  if (!value) {
    throw new Error('useSession needs a SessionGate above it');
  }
  return value;
}
