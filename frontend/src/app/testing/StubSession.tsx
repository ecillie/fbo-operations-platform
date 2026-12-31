import { QueryClient } from '@tanstack/react-query';
import type { ReactNode } from 'react';

import {
  createSessionApiClient,
  SessionContext,
  type SessionContextValue,
  type SignedInSession,
} from '../session/session';

const api = createSessionApiClient(new QueryClient());

const everySection: SignedInSession['capabilities'] = [
  'OPERATIONS_READ',
  'VISITS_READ',
  'AIRCRAFT_READ',
  'PARKING_READ',
  'SERVICES_READ',
  'FLEET_READ',
  'FUEL_READ',
  'WORKFORCE_READ',
  'TASKS_READ',
  'ADMINISTRATION_READ',
];

/** For tests of routes that need a session but do not read one. */
export function StubSession({
  status,
  capabilities = everySection,
  children,
}: {
  status: 'signed-in' | 'signed-out';
  capabilities?: SignedInSession['capabilities'];
  children: ReactNode;
}) {
  const session: SessionContextValue['session'] =
    status === 'signed-in'
      ? {
          status,
          workerId: '1',
          role: 'VIEWER',
          capabilities,
          airportTimezone: 'America/New_York',
        }
      : { status };
  return (
    <SessionContext.Provider
      value={{
        session,
        api,
        refresh: () => Promise.resolve(),
        signOut: () => Promise.resolve(),
      }}
    >
      {children}
    </SessionContext.Provider>
  );
}
