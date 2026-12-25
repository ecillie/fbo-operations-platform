import Button from '@mui/material/Button';
import Drawer from '@mui/material/Drawer';
import { useRef, useState, type RefObject } from 'react';

import { NavigationList } from './NavigationList';
import { focusPage } from './useFocusOnRouteChange';

// The Menu button and the overlay it opens. The drawer is portalled, so it can sit beside
// the button.
export function NarrowNavigation({
  mainRef,
  width,
}: {
  mainRef: RefObject<HTMLElement | null>;
  width: number;
}) {
  const [open, setOpen] = useState(false);
  const followedLink = useRef(false);

  const openOverlay = () => {
    followedLink.current = false;
    setOpen(true);
  };

  const followLink = () => {
    followedLink.current = true;
    setOpen(false);
  };

  // The closing overlay hands focus back to the menu button. After a link, the user wants the
  // page instead, unless the page has already taken focus itself.
  const focusPageAfterLink = () => {
    const main = mainRef.current;
    if (followedLink.current && main && !main.contains(document.activeElement)) {
      focusPage(main);
    }
  };

  return (
    <>
      <nav aria-label="Main">
        <Button aria-haspopup="dialog" aria-expanded={open} onClick={openOverlay}>
          Menu
        </Button>
      </nav>
      <Drawer
        open={open}
        onClose={() => setOpen(false)}
        slotProps={{
          paper: { 'aria-label': 'Navigation', sx: { width } },
          transition: { onExited: focusPageAfterLink },
        }}
      >
        <Button onClick={() => setOpen(false)} sx={{ alignSelf: 'flex-end', m: 1 }}>
          Close
        </Button>
        <nav aria-label="Main">
          <NavigationList onSelect={followLink} />
        </nav>
      </Drawer>
    </>
  );
}
