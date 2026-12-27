import { QueryClient } from '@tanstack/react-query';
import type { ReactNode } from 'react';

import { createSessionApiClient, SessionContext, type SessionContextValue } from './session';

const api = createSessionApiClient(new QueryClient());

/** For tests of routes that need a session but do not read one. */
export function StubSession({
  status,
  children,
}: {
  status: 'signed-in' | 'signed-out';
  children: ReactNode;
}) {
  const session: SessionContextValue['session'] =
    status === 'signed-in'
      ? { status, workerId: '1', role: 'VIEWER', capabilities: [] }
      : { status };
  return (
    <SessionContext.Provider value={{ session, api, refresh: () => Promise.resolve() }}>
      {children}
    </SessionContext.Provider>
  );
}
