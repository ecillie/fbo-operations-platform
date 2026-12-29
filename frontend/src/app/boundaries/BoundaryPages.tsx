import Alert from '@mui/material/Alert';
import Box from '@mui/material/Box';
import Button from '@mui/material/Button';
import Link from '@mui/material/Link';
import Typography from '@mui/material/Typography';
import { useEffect, useRef } from 'react';
import { Link as RouterLink, Navigate, useSearchParams } from 'react-router';

import { PageHeading } from '../../shared';
import { useSession } from '../session/session';
import { localRoute, signInHref } from '../session/signIn';
import { focusPage } from '../shell/useFocusOnRouteChange';

// The reasons the backend gives when it sends a failed sign-in here.
const signInFailures = new Map([
  ['failed', 'Sign-in did not succeed. Try again, or ask an administrator to check your account.'],
  ['unavailable', 'Sign-in is unavailable right now. Try again in a moment.'],
]);

export function NotFoundPage() {
  return (
    <>
      <PageHeading title="Page not found" />
      <Typography color="textSecondary" gutterBottom>
        There is no page at this address.
      </Typography>
      <Link component={RouterLink} to="/operations">
        Back to operations
      </Link>
    </>
  );
}

// Outside the shell, so it brings its own main landmark.
export function SignInRequiredPage() {
  const { session } = useSession();
  const [params] = useSearchParams();
  const returnTo = localRoute(params.get('returnTo'));
  const failure = signInFailures.get(params.get('reason') ?? '');
  const main = useRef<HTMLElement>(null);
  // A reason means this screen replaced a signed-in one, which took the focused element with it.
  const replacedSignedIn = session.status === 'signed-out' && session.reason !== undefined;

  useEffect(() => {
    if (replacedSignedIn) {
      focusPage(main.current);
    }
  }, [replacedSignedIn]);

  if (session.status === 'signed-in') {
    return <Navigate to={returnTo ?? '/'} replace />;
  }
  const { reason } = session;
  const signedOut = reason === 'by-choice';
  let notice = failure;
  if (!notice && signedOut) {
    notice =
      'Your identity provider may still have you signed in, so signing in again might not ask for your password.';
  } else if (!notice && reason === 'ended') {
    notice = 'Your session ended. Sign in again to continue.';
  }
  return (
    <Box component="main" ref={main} sx={{ p: 3 }}>
      <PageHeading title={signedOut ? 'Signed out' : 'Sign-in required'} />
      {notice && (
        <Alert severity={failure ? 'error' : 'info'} sx={{ mb: 2 }}>
          {notice}
        </Alert>
      )}
      <Typography color="textSecondary" gutterBottom>
        {signedOut
          ? 'You are signed out of FBO Manager.'
          : 'You need to sign in to use FBO Manager.'}
      </Typography>
      {/* A plain link, because signing in leaves the app for the backend. */}
      <Button variant="contained" href={signInHref(returnTo)}>
        Sign in
      </Button>
    </Box>
  );
}

export function ForbiddenPage() {
  return (
    <>
      <PageHeading title="Access denied" />
      <Typography color="textSecondary">You do not have permission to see this page.</Typography>
    </>
  );
}

// The error pages never read the error, so nothing from it can reach the screen.
export function PageErrorPage() {
  return (
    <>
      <PageHeading title="Something went wrong" />
      <Typography color="textSecondary">
        This page could not be shown. Choose another page from the menu.
      </Typography>
    </>
  );
}

// Replaces the shell, so it brings its own main landmark.
export function RootErrorPage() {
  return (
    <Box component="main" sx={{ p: 3 }}>
      <PageHeading title="Something went wrong" />
      <Typography color="textSecondary" gutterBottom>
        FBO Manager could not be shown.
      </Typography>
      {/* A plain link loads the app afresh. */}
      <Link href="/operations">Reload FBO Manager</Link>
    </Box>
  );
}
