import { Navigate, Outlet, useLocation } from 'react-router';

import { useSession } from './session';
import { signInRoute } from './signIn';

/** Sends a signed-out visitor to the sign-in screen instead of showing the routes below. */
export function RequireSession() {
  const { session } = useSession();
  const location = useLocation();

  if (session.status === 'signed-out') {
    return <Navigate to={signInRoute(location)} replace />;
  }
  return <Outlet />;
}
