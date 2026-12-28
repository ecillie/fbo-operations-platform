import Alert from '@mui/material/Alert';
import Box from '@mui/material/Box';
import Portal from '@mui/material/Portal';
import Snackbar from '@mui/material/Snackbar';
import { QueryClientProvider, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ReactNode } from 'react';

import { LoadingState, PageHeading, UnavailableState } from '../../shared';
import { refreshSession, SessionContext, sessionQuery } from './session';
import { toSessionState } from './sessionState';
import {
  useLostSession,
  useRefreshOnFocus,
  useSessionApiClient,
  useSignOut,
  useWorkerCache,
} from './useSessionLifecycle';

function useSessionState() {
  const queryClient = useQueryClient();
  const { api, isStaleTokenFor, dismissStaleToken } = useSessionApiClient();
  const { data, error } = useQuery(sessionQuery(api, queryClient));
  const lost = useLostSession(data);
  const { signOutPhase, signOut } = useSignOut(api, !!data);
  const { pagesClient, pagesKey } = useWorkerCache(data);
  useRefreshOnFocus();

  return {
    state: toSessionState({ data, error, lost, signOutPhase }),
    api,
    refresh: () => refreshSession(queryClient),
    signOut,
    pagesClient,
    pagesKey,
    staleToken: isStaleTokenFor(data?.workerId),
    dismissStaleToken: () => dismissStaleToken(data?.workerId),
  };
}

/**
 * Holds back its children until the session is read, and supplies it to them, with a query cache
 * of the signed-in worker's own.
 */
export function SessionGate({ children }: { children: ReactNode }) {
  const { state, api, refresh, signOut, pagesClient, pagesKey, staleToken, dismissStaleToken } =
    useSessionState();

  if (state.status === 'loading') {
    return (
      <Box component="main" sx={{ p: 3 }}>
        <LoadingState message="Loading FBO Manager" />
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
      <QueryClientProvider key={pagesKey} client={pagesClient}>
        {children}
      </QueryClientProvider>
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
