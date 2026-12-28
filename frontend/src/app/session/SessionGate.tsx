import Alert from '@mui/material/Alert';
import Box from '@mui/material/Box';
import Portal from '@mui/material/Portal';
import Snackbar from '@mui/material/Snackbar';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import type { ReactNode } from 'react';

import { LoadingState, PageHeading, UnavailableState } from '../../shared';
import { refreshSession, SessionContext, sessionQuery } from './session';
import { toSessionState } from './sessionState';
import {
  ClearCachedData,
  useCacheOwner,
  useLostSession,
  usePurgeOnLoss,
  useRefreshOnFocus,
  useSessionApiClient,
  useSignOut,
} from './useSessionLifecycle';

function useSessionState() {
  const queryClient = useQueryClient();
  const { api, isStaleTokenFor, dismissStaleToken } = useSessionApiClient();
  const { data, error } = useQuery(sessionQuery(api, queryClient));
  const lost = useLostSession(data);
  const { signOutPhase, signOut } = useSignOut(api, !!data);
  const { replaced, releaseCache } = useCacheOwner(data);
  useRefreshOnFocus();
  usePurgeOnLoss(lost);

  return {
    state: toSessionState({ data, error, lost, replaced, signOutPhase }),
    api,
    refresh: () => refreshSession(queryClient),
    signOut,
    replaced,
    releaseCache,
    staleToken: isStaleTokenFor(data?.workerId),
    dismissStaleToken,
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
