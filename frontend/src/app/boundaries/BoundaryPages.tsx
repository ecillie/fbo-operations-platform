import Box from '@mui/material/Box';
import Link from '@mui/material/Link';
import Typography from '@mui/material/Typography';
import { Link as RouterLink } from 'react-router';

import { PageHeading } from '../PlaceholderPage';

export function NotFoundPage() {
  return (
    <>
      <PageHeading title="Page not found" />
      <Typography color="text.secondary" gutterBottom>
        There is no page at this address.
      </Typography>
      <Link component={RouterLink} to="/operations">
        Back to operations
      </Link>
    </>
  );
}

export function SignInRequiredPage() {
  return (
    <>
      <PageHeading title="Sign-in required" />
      <Typography color="text.secondary">You need to sign in to see this page.</Typography>
    </>
  );
}

export function ForbiddenPage() {
  return (
    <>
      <PageHeading title="Access denied" />
      <Typography color="text.secondary">You do not have permission to see this page.</Typography>
    </>
  );
}

// The error pages never read the error, so nothing from it can reach the screen.
export function PageErrorPage() {
  return (
    <>
      <PageHeading title="Something went wrong" />
      <Typography color="text.secondary">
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
      <Typography color="text.secondary" gutterBottom>
        FBO Manager could not be shown.
      </Typography>
      {/* A plain link loads the app afresh. */}
      <Link href="/operations">Reload FBO Manager</Link>
    </Box>
  );
}
