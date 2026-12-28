import { Navigate } from 'react-router';

import { useSession } from '../session/session';
import { signInRoute } from '../session/signIn';
import { useReadableSections } from './navigation';
import { SessionCapabilities } from './SessionCapabilities';

function FirstReadableSection() {
  // Never empty: some sections need no capability.
  const [first] = useReadableSections();
  return <Navigate to={first.path} replace />;
}

/** The root address: the first section the worker may open. */
export function HomeRedirect() {
  const { session } = useSession();

  // A signed-out visitor is asked to sign in for this address.
  if (session.status === 'signed-out') {
    return <Navigate to={signInRoute({ pathname: '/', search: '' })} replace />;
  }
  return (
    <SessionCapabilities>
      <FirstReadableSection />
    </SessionCapabilities>
  );
}
