import AppBar from '@mui/material/AppBar';
import Box from '@mui/material/Box';
import Button from '@mui/material/Button';
import Drawer from '@mui/material/Drawer';
import Link from '@mui/material/Link';
import List from '@mui/material/List';
import ListItem from '@mui/material/ListItem';
import ListItemButton from '@mui/material/ListItemButton';
import ListItemText from '@mui/material/ListItemText';
import { useTheme } from '@mui/material/styles';
import Toolbar from '@mui/material/Toolbar';
import Typography from '@mui/material/Typography';
import useMediaQuery from '@mui/material/useMediaQuery';
import { useEffect, useRef, useState } from 'react';
import { NavLink, Outlet, useLocation } from 'react-router';

import { navigation } from './navigation';

const mainId = 'main-content';
const sidebarWidth = 240;

// A page's focusable heading, or the main content when it has none.
function focusPage(main: HTMLElement | null) {
  (main?.querySelector<HTMLElement>('h1[tabindex]') ?? main)?.focus();
}

function NavigationList({ onSelect }: { onSelect?: () => void }) {
  return (
    <List>
      {navigation.map(({ path, label }) => (
        <ListItem key={path} disablePadding>
          <ListItemButton
            component={NavLink}
            to={path}
            onClick={onSelect}
            sx={{
              '&[aria-current="page"]': { color: 'primary.main', bgcolor: 'action.selected' },
              // The entry spans its panel, so a ring outside it would be cut off at the sides.
              '&.Mui-focusVisible': { outlineOffset: -2 },
            }}
          >
            <ListItemText primary={label} />
          </ListItemButton>
        </ListItem>
      ))}
    </List>
  );
}

export function AppShell() {
  const theme = useTheme();
  const isWide = useMediaQuery(theme.breakpoints.up('lg'), { noSsr: true });
  const [open, setOpen] = useState(false);
  const followedLink = useRef(false);
  const mainRef = useRef<HTMLElement>(null);

  const { pathname } = useLocation();
  const focusedPathname = useRef(pathname);

  // Only a change of page moves focus: on first load the skip link has to stay first.
  useEffect(() => {
    if (focusedPathname.current !== pathname) {
      focusedPathname.current = pathname;
      focusPage(mainRef.current);
    }
  }, [pathname]);

  // Widening the window removes the overlay, so it must not come back open on narrowing.
  if (isWide && open) {
    setOpen(false);
  }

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
    <Box sx={{ display: 'flex', flexDirection: 'column', minHeight: '100vh' }}>
      <Link
        href={`#${mainId}`}
        onClick={(event) => {
          // Moving focus directly keeps the fragment out of the router's history.
          event.preventDefault();
          mainRef.current?.focus();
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
      <AppBar position="static" color="transparent">
        <Toolbar sx={{ gap: 2 }}>
          {!isWide && (
            <nav aria-label="Main">
              <Button aria-haspopup="dialog" aria-expanded={open} onClick={openOverlay}>
                Menu
              </Button>
            </nav>
          )}
          <Typography component="p" variant="h6">
            FBO Manager
          </Typography>
        </Toolbar>
      </AppBar>
      <Box sx={{ display: 'flex', flexGrow: 1 }}>
        {isWide ? (
          <Box
            component="nav"
            aria-label="Main"
            sx={{ width: sidebarWidth, flexShrink: 0, borderRight: 1, borderColor: 'divider' }}
          >
            <NavigationList />
          </Box>
        ) : (
          <Drawer
            open={open}
            onClose={() => setOpen(false)}
            slotProps={{
              paper: { 'aria-label': 'Navigation', sx: { width: sidebarWidth } },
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
        )}
        <Box
          component="main"
          id={mainId}
          ref={mainRef}
          tabIndex={-1}
          sx={{ flexGrow: 1, minWidth: 0, p: 3 }}
        >
          <Outlet />
        </Box>
      </Box>
    </Box>
  );
}
