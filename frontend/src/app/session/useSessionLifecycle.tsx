import { focusManager, type QueryClient, useQueryClient } from '@tanstack/react-query';
import { useCallback, useEffect, useState } from 'react';

import { type ApiClient, ApiFailure, type Schemas } from '../../api';
import { confirmSession, createSessionApiClient, refreshSession, sessionQueryKey } from './session';
import type { SignOutPhase } from './sessionState';

/** Removes every cached query and mutation but the session. */
function clearCachedData(queryClient: QueryClient) {
  queryClient.removeQueries({
    predicate: ({ queryKey }) => queryKey[0] !== sessionQueryKey[0],
  });
  queryClient.getMutationCache().clear();
}

/** Rendered in place of the signed-in pages, so that they are gone before their data is. */
export function ClearCachedData({ onCleared }: { onCleared: () => void }) {
  const queryClient = useQueryClient();
  useEffect(() => {
    clearCachedData(queryClient);
    onCleared();
  }, [queryClient, onCleared]);
  return null;
}

/** The API client of the page, and whose save it last refused for a stale token. */
export function useSessionApiClient() {
  const queryClient = useQueryClient();
  // The worker whose save was refused for a stale token: the re-read may find another worker.
  const [refusedWorker, setRefusedWorker] = useState<string>();
  const [api] = useState(() => {
    let sender: string | undefined;
    return createSessionApiClient(queryClient, (change) => {
      if (change === 'hide') {
        sender = queryClient.getQueryData<Schemas['Session'] | null>(sessionQueryKey)?.workerId;
      }
      setRefusedWorker(change === 'show' ? sender : undefined);
    });
  });
  return {
    api,
    isStaleTokenFor: (workerId: string | undefined) =>
      refusedWorker !== undefined && refusedWorker === workerId,
    dismissStaleToken: () => setRefusedWorker(undefined),
  };
}

/** True when the page had a session and now finds none. */
export function useLostSession(data: Schemas['Session'] | null | undefined) {
  const [hadSession, setHadSession] = useState(false);
  if (data && !hadSession) {
    setHadSession(true);
  }
  return data === null && hadSession;
}

/** Tells when another worker signed in over the one whose data the cache holds. */
export function useCacheOwner(data: Schemas['Session'] | null | undefined) {
  // The worker whose data the cache holds.
  const [cacheOwner, setCacheOwner] = useState<string>();
  if (data && cacheOwner === undefined) {
    setCacheOwner(data.workerId);
  }
  if (data === null && cacheOwner !== undefined) {
    setCacheOwner(undefined);
  }
  // Another worker signed in over this one, which ends the first one's session.
  const replaced = !!data && cacheOwner !== undefined && data.workerId !== cacheOwner;
  // The next render takes the worker signed in by then as the owner.
  const releaseCache = useCallback(() => setCacheOwner(undefined), []);
  return { replaced, releaseCache };
}

/** A session can end, or its capabilities change, while the window is in the background. */
export function useRefreshOnFocus() {
  const queryClient = useQueryClient();
  useEffect(
    () =>
      focusManager.subscribe((focused) => {
        if (focused) {
          void refreshSession(queryClient);
        }
      }),
    [queryClient],
  );
}

/** Removes the cached data of a session that is lost. */
export function usePurgeOnLoss(lost: boolean) {
  const queryClient = useQueryClient();
  // An effect, so that the signed-in pages are gone before their data is.
  useEffect(() => {
    if (lost) {
      clearCachedData(queryClient);
    }
  }, [lost, queryClient]);
}

/** Sign-out and how far it has got. A session read after it has finished starts over. */
export function useSignOut(api: ApiClient, hasSession: boolean) {
  const queryClient = useQueryClient();
  const [signOutPhase, setSignOutPhase] = useState<SignOutPhase>('none');
  if (hasSession && signOutPhase === 'done') {
    setSignOutPhase('none');
  }

  async function signOut() {
    // Set before sending, so that a read finding no session meanwhile does not say "session ended".
    setSignOutPhase('pending');
    try {
      await api.POST('/auth/logout').catch(async (error: unknown) => {
        if (!(error instanceof ApiFailure && error.kind === 'unauthenticated')) {
          throw error;
        }
        // A rotated cookie is refused too, so only a read can say the session is gone. A read
        // that fails does not say it.
        const session = await confirmSession(api).catch(() => undefined);
        if (session !== null) {
          throw error;
        }
      });
    } catch (error) {
      setSignOutPhase('none');
      throw error;
    }
    // A read still running could bring the old session back.
    await queryClient.cancelQueries({ queryKey: sessionQueryKey });
    queryClient.setQueryData(sessionQueryKey, null);
    setSignOutPhase('done');
  }

  return { signOutPhase, signOut };
}
