import Link from '@mui/material/Link';
import type { RefObject } from 'react';

export function SkipLink({
  targetId,
  targetRef,
}: {
  targetId: string;
  targetRef: RefObject<HTMLElement | null>;
}) {
  return (
    <Link
      href={`#${targetId}`}
      onClick={(event) => {
        // Moving focus directly keeps the fragment out of the router's history.
        event.preventDefault();
        targetRef.current?.focus();
      }}
      sx={{
        position: 'absolute',
        top: 8,
        left: 8,
        zIndex: 'tooltip',
        px: 2,
        py: 1,
        bgcolor: 'background.paper',
        transform: 'translateY(-200%)',
        '&:focus': { transform: 'none' },
      }}
    >
      Skip to main content
    </Link>
  );
}
