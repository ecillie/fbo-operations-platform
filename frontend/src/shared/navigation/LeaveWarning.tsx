import Button from '@mui/material/Button';
import { useEffect } from 'react';
import { useBlocker } from 'react-router';

import { AppDialog } from '../dialogs/AppDialog';

function warnBeforeUnload(event: BeforeUnloadEvent) {
  event.preventDefault();
}

export function LeaveWarning({ when, message }: { when: boolean; message: string }) {
  const blocker = useBlocker(when);
  const stay = () => blocker.reset?.();

  useEffect(() => {
    if (!when) return;
    window.addEventListener('beforeunload', warnBeforeUnload);
    return () => window.removeEventListener('beforeunload', warnBeforeUnload);
  }, [when]);

  return (
    <AppDialog
      open={blocker.state === 'blocked'}
      title="Leave this page?"
      onClose={stay}
      actions={
        <>
          <Button onClick={stay}>Stay</Button>
          <Button onClick={() => blocker.proceed?.()}>Leave</Button>
        </>
      }
    >
      {message}
    </AppDialog>
  );
}
