import Alert from '@mui/material/Alert';
import Box from '@mui/material/Box';
import Button from '@mui/material/Button';
import Typography from '@mui/material/Typography';
import { useState } from 'react';

import { useSession } from '../session/session';

/** `FUEL_MANAGER` as "Fuel manager". */
function roleLabel(role: string) {
  const words = role.toLowerCase().replaceAll('_', ' ');
  return words.charAt(0).toUpperCase() + words.slice(1);
}

/** The signed-in worker's role and the way to sign out. */
export function SessionControls() {
  const { session, signOut } = useSession();
  const [status, setStatus] = useState<'idle' | 'pending' | 'failed'>('idle');

  if (session.status !== 'signed-in') {
    return null;
  }

  const attempt = () => {
    setStatus('pending');
    // Success takes the shell, and this with it, off the screen.
    signOut().catch(() => setStatus('failed'));
  };

  return (
    <>
      <Box sx={{ display: 'flex', alignItems: 'center', gap: 2, ml: 'auto' }}>
        <Typography component="p">{roleLabel(session.role)}</Typography>
        <Button onClick={attempt} disabled={status === 'pending'}>
          Sign out
        </Button>
      </Box>
      {status === 'failed' && (
        <Alert
          severity="error"
          sx={{ width: '100%', mb: 1 }}
          action={
            <Button color="inherit" onClick={attempt}>
              Retry
            </Button>
          }
        >
          Sign out did not work. You are still signed in.
        </Alert>
      )}
    </>
  );
}
