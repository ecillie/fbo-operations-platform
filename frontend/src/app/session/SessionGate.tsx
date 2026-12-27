import Alert from '@mui/material/Alert';
import Box from '@mui/material/Box';
import Portal from '@mui/material/Portal';
import Snackbar from '@mui/material/Snackbar';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { type ReactNode, useEffect, useState } from 'react';

import { ApiFailure } from '../../api';
import { LoadingState, PageHeading, UnavailableState } from '../../shared';
import {
  createSessionApiClient,
  refreshSession,
  SessionContext,
  sessionQuery,
  sessionQueryKey,
  type SessionState,
} from './session';

function useSessionState() {
  const queryClient = useQueryClient();
  const [staleToken, setStaleToken] = useState(false);
  const [api] = useState(() => createSessionApiClient(queryClient, setStaleToken));
  const { data, error } = useQuery(sessionQuery(api, queryClient));
  const [hadSession, setHadSession] = useState(false);
  if (data && !hadSession) {
    setHadSession(true);
  }
  const ended = data === null && hadSession;

  // An effect, so that the signed-in pages are gone before their data is.
  useEffect(() => {
    if (ended) {
      queryClient.removeQueries({
        predicate: ({ queryKey }) => queryKey[0] !== sessionQueryKey[0],
      });
      queryClient.getMutationCache().clear();
    }
  }, [ended, queryClient]);

  // A confirmed answer wins over a later failed read, so the app stays up through one.
  let state: SessionState;
  if (data === null) {
    state = { status: 'signed-out', ended };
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
    staleToken,
    dismissStaleToken: () => setStaleToken(false),
  };
}

/** Holds back its children until the session is read, and supplies it to them. */
export function SessionGate({ children }: { children: ReactNode }) {
  const { state, api, refresh, staleToken, dismissStaleToken } = useSessionState();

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
    <SessionContext.Provider value={{ session: state, api, refresh }}>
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
