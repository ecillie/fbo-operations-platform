import { focusManager, useQueryClient } from '@tanstack/react-query';
import { useEffect, useRef, useState } from 'react';

import { type ApiClient, ApiFailure, createQueryClient, type Schemas } from '../../api';
import { confirmSession, createSessionApiClient, refreshSession, sessionQueryKey } from './session';
import type { SignOutPhase } from './sessionState';

/** The API client of the page, and whose saves were refused for a stale token. */
export function useSessionApiClient() {
  const queryClient = useQueryClient();
  // The workers to warn. Another worker can sign in before a refusal arrives, so one worker's
  // refusal leaves the warning of another alone.
  const [refusedWorkers, setRefusedWorkers] = useState<readonly string[]>([]);
  const [api] = useState(() =>
    createSessionApiClient(queryClient, (change, sender) => {
      setRefusedWorkers((workers) => {
        const others = workers.filter((worker) => worker !== sender);
        return change === 'show' && sender !== undefined ? [...others, sender] : others;
      });
    }),
  );
  return {
    api,
    isStaleTokenFor: (workerId: string | undefined) =>
      workerId !== undefined && refusedWorkers.includes(workerId),
    dismissStaleToken: (workerId: string | undefined) =>
      setRefusedWorkers((workers) => workers.filter((worker) => worker !== workerId)),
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

/**
 * The query cache for the pages: one for each worker who signs in, dropped when another worker
 * signs in or the session is lost. A save still running keeps the cache it started with, so what it
 * writes when it finishes is out of reach. `pagesKey` changes with the cache, so that the pages
 * remount: a mounted `useMutation` would hand its running save the new cache.
 */
export function useWorkerCache(data: Schemas['Session'] | null | undefined) {
  const [cache, setCache] = useState(() => ({
    worker: null as string | null,
    client: createQueryClient(),
    key: 0,
  }));
  // A read with no answer yet says nothing about who is signed in.
  const worker = data === undefined ? cache.worker : (data?.workerId ?? null);
  if (worker !== cache.worker) {
    // A cache made for nobody is still empty, so the next worker can have it.
    const fresh = cache.worker === null;
    setCache({
      worker,
      client: fresh ? cache.client : createQueryClient(),
      key: fresh ? cache.key : cache.key + 1,
    });
  }

  // Frees what a dropped cache holds. An effect, so that the pages reading it are gone first.
  const held = useRef(cache.client);
  useEffect(() => {
    if (held.current !== cache.client) {
      held.current.clear();
      held.current = cache.client;
    }
  }, [cache.client]);

  return { pagesClient: cache.client, pagesKey: cache.key };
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
