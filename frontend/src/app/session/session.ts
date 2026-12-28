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

/**
 * Reads the session again. A read already running is cancelled, so that the answer is from after
 * this call. The session read must not ask for this itself: it would restart without end.
 */
export async function refreshSession(queryClient: QueryClient) {
  await queryClient.cancelQueries({ queryKey: sessionQueryKey });
  await queryClient.invalidateQueries({ queryKey: sessionQueryKey });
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
 * The API client of the app: its session facts come from the query cache. A request refused with
 * 401 or 403 reads the session again. One refused for a stale CSRF token is not sent again, and
 * `onStaleToken` is called with `false` when that read starts and with `true` when it is over.
 */
export function createSessionApiClient(
  queryClient: QueryClient,
  onStaleToken?: (reread: boolean) => void,
) {
  const api = createApiClient({
    session: {
      getCsrfToken: () =>
        queryClient.getQueryData<Schemas['Session'] | null>(sessionQueryKey)?.csrfToken,
      // Left to the middleware below, which knows what was refused.
      onUnauthorized: () => {},
    },
  });
  api.use({
    async onResponse({ response, schemaPath }) {
      const refused = response.status === 401 || response.status === 403;
      // The session read handles its own refusals.
      if (!refused || schemaPath === '/api/v1/session') {
        return;
      }
      // Signing out saves nothing and reports its own failure.
      const stale = schemaPath !== '/auth/logout' && (await isStaleCsrfToken(response));
      const report = stale ? onStaleToken : undefined;
      report?.(false);
      // Not awaited, so that the request's time limit does not run over it.
      void refreshSession(queryClient).then(() => report?.(true));
    },
  });
  return api;
}

async function readSession(api: ApiClient, signal?: AbortSignal) {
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

/**
 * Reads the session outside the query cache, so that refreshSession cannot cancel the read. A
 * rotated cookie is refused too, so `null` is answered only when a second read also finds nothing.
 */
export async function confirmSession(api: ApiClient) {
  return (await readSession(api)) ?? readSession(api);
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
    // SessionGate reads on focus itself: this refetch would join a read already running.
    refetchOnWindowFocus: false,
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
