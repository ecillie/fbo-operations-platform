import Box from '@mui/material/Box';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { type ReactNode, useState } from 'react';

import { ApiFailure } from '../../api';
import { LoadingState, PageHeading, UnavailableState } from '../../shared';
import {
  createSessionApiClient,
  refreshSession,
  SessionContext,
  sessionQuery,
  type SessionState,
} from './session';

function useSessionState() {
  const queryClient = useQueryClient();
  const [api] = useState(() => createSessionApiClient(queryClient));
  const { data, error } = useQuery(sessionQuery(api, queryClient));

  // A confirmed answer wins over a later failed read, so the app stays up through one.
  let state: SessionState;
  if (data === null) {
    state = { status: 'signed-out' };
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

  return { state, api, refresh: () => refreshSession(queryClient) };
}

/** Holds back its children until the session is read, and supplies it to them. */
export function SessionGate({ children }: { children: ReactNode }) {
  const { state, api, refresh } = useSessionState();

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
    </SessionContext.Provider>
  );
}
