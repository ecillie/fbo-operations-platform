import Alert from '@mui/material/Alert';
import Box from '@mui/material/Box';
import Portal from '@mui/material/Portal';
import Snackbar from '@mui/material/Snackbar';
import { focusManager, type QueryClient, useQuery, useQueryClient } from '@tanstack/react-query';
import { type ReactNode, useCallback, useEffect, useState } from 'react';

import { ApiFailure, type Schemas } from '../../api';
import { LoadingState, PageHeading, UnavailableState } from '../../shared';
import {
  confirmSession,
  createSessionApiClient,
  refreshSession,
  SessionContext,
  sessionQuery,
  sessionQueryKey,
  type SessionState,
} from './session';

/** Removes every cached query and mutation but the session. */
function clearCachedData(queryClient: QueryClient) {
  queryClient.removeQueries({
    predicate: ({ queryKey }) => queryKey[0] !== sessionQueryKey[0],
  });
  queryClient.getMutationCache().clear();
}

/** Rendered in place of the signed-in pages, so that they are gone before their data is. */
function ClearCachedData({ onCleared }: { onCleared: () => void }) {
  const queryClient = useQueryClient();
  useEffect(() => {
    clearCachedData(queryClient);
    onCleared();
  }, [queryClient, onCleared]);
  return null;
}

function useSessionState() {
  const queryClient = useQueryClient();
  // The worker whose save was refused for a stale token: the re-read may find another worker.
  const [refusedWorker, setRefusedWorker] = useState<string>();
  const [api] = useState(() => {
    let sender: string | undefined;
    return createSessionApiClient(queryClient, (reread) => {
      if (!reread) {
        sender = queryClient.getQueryData<Schemas['Session'] | null>(sessionQueryKey)?.workerId;
      }
      setRefusedWorker(reread ? sender : undefined);
    });
  });
  const { data, error } = useQuery(sessionQuery(api, queryClient));
  const [hadSession, setHadSession] = useState(false);
  if (data && !hadSession) {
    setHadSession(true);
  }
  const [signOutPhase, setSignOutPhase] = useState<'none' | 'pending' | 'done'>('none');
  if (data && signOutPhase === 'done') {
    setSignOutPhase('none');
  }
  const lost = data === null && hadSession;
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

  // A session can end, or its capabilities change, while the window is in the background.
  useEffect(
    () =>
      focusManager.subscribe((focused) => {
        if (focused) {
          void refreshSession(queryClient);
        }
      }),
    [queryClient],
  );

  // An effect, so that the signed-in pages are gone before their data is.
  useEffect(() => {
    if (lost) {
      clearCachedData(queryClient);
    }
  }, [lost, queryClient]);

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

  // A confirmed answer wins over a later failed read, so the app stays up through one.
  let state: SessionState;
  if (data === null) {
    state =
      signOutPhase === 'none'
        ? { status: 'signed-out', ended: lost }
        : { status: 'signed-out', byChoice: true };
  } else if (replaced) {
    // Keeps the pages off the screen until the cache is clear, and remounts them.
    state = { status: 'loading' };
  } else if (data) {
    const { workerId, role, capabilities } = data;
    state = { status: 'signed-in', workerId, role, capabilities };
  } else if (error) {
    state = {
      status: 'unavailable',
      requestId: error instanceof ApiFailure ? error.requestId : undefined,
    };
  } else {
    state = { status: 'loading' };
  }

  return {
    state,
    api,
    refresh: () => refreshSession(queryClient),
    signOut,
    replaced,
    releaseCache,
    staleToken: refusedWorker !== undefined && refusedWorker === data?.workerId,
    dismissStaleToken: () => setRefusedWorker(undefined),
  };
}

/** Holds back its children until the session is read, and supplies it to them. */
export function SessionGate({ children }: { children: ReactNode }) {
  const { state, api, refresh, signOut, replaced, releaseCache, staleToken, dismissStaleToken } =
    useSessionState();

  if (state.status === 'loading') {
    return (
      <Box component="main" sx={{ p: 3 }}>
        <LoadingState message="Loading FBO Manager" />
        {replaced && <ClearCachedData onCleared={releaseCache} />}
      </Box>
    );
  }
  if (state.status === 'unavailable') {
    return (
      <Box component="main" sx={{ p: 3 }}>
        <PageHeading title="FBO Manager is unavailable" />
        <UnavailableState
          message="Your session could not be checked. Try again in a moment."
          requestId={state.requestId}
          onRetry={() => void refresh()}
        />
      </Box>
    );
  }
  return (
    <SessionContext.Provider value={{ session: state, api, refresh, signOut }}>
      {children}
      {staleToken && state.status === 'signed-in' && (
        // In a portal added now, so that an open dialog does not hide it from assistive technology.
        <Portal>
          <Snackbar open anchorOrigin={{ vertical: 'bottom', horizontal: 'center' }}>
            <Alert severity="warning" onClose={dismissStaleToken}>
              Your change was not saved. Try again.
            </Alert>
          </Snackbar>
        </Portal>
      )}
    </SessionContext.Provider>
  );
}
