import type { ReactNode } from 'react';
import { Outlet } from 'react-router';

import { CapabilitiesProvider } from '../../shared';
import { useSession } from '../session/session';

/** Gives the session's capabilities to everything below, features included. */
export function SessionCapabilities({ children = <Outlet /> }: { children?: ReactNode }) {
  const { session } = useSession();
  return (
    <CapabilitiesProvider capabilities={session.status === 'signed-in' ? session.capabilities : []}>
      {children}
    </CapabilitiesProvider>
  );
}
