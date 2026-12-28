import { Navigate, Outlet, useLocation } from 'react-router';

import { useSession } from './session';
import { signInRoute } from './signIn';

/** Sends a signed-out visitor to the sign-in screen instead of showing the routes below. */
export function RequireSession() {
  const { session } = useSession();
  const location = useLocation();

  if (session.status === 'signed-out') {
    // Signing out keeps no route: the next person to sign in here may be someone else.
    const to = session.reason === 'by-choice' ? '/sign-in-required' : signInRoute(location);
    return <Navigate to={to} replace />;
  }
  return <Outlet />;
}
