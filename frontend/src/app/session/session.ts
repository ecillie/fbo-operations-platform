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

export type SessionState =
  | { status: 'loading' }
  | SignedInSession
  | { status: 'signed-out' }
  | { status: 'unavailable'; requestId?: string };

/** The key of the session in the query cache. Its data is `null` when nobody is signed in. */
export const sessionQueryKey = ['session'] as const;

/** Reads the session again. A read already running is joined, not restarted. */
export function refreshSession(queryClient: QueryClient) {
  return queryClient.invalidateQueries({ queryKey: sessionQueryKey }, { cancelRefetch: false });
}

/** The API client of the app: its session facts come from the query cache. */
export function createSessionApiClient(queryClient: QueryClient) {
  return createApiClient({
    session: {
      getCsrfToken: () =>
        queryClient.getQueryData<Schemas['Session'] | null>(sessionQueryKey)?.csrfToken,
      // Also called for the session read's own 401, which must not restart itself without end.
      onUnauthorized: () => void refreshSession(queryClient),
    },
  });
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
  session: SignedInSession | { status: 'signed-out' };
  api: ApiClient;
  refresh: () => Promise<void>;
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
