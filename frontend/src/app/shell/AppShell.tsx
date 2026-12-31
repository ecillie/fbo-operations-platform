import AppBar from '@mui/material/AppBar';
import Box from '@mui/material/Box';
import { useTheme } from '@mui/material/styles';
import Toolbar from '@mui/material/Toolbar';
import Typography from '@mui/material/Typography';
import useMediaQuery from '@mui/material/useMediaQuery';
import { useRef } from 'react';
import { Outlet } from 'react-router';

import { NarrowNavigation } from './NarrowNavigation';
import { NavigationList } from './NavigationList';
import { SessionControls } from './SessionControls';
import { SkipLink } from './SkipLink';
import { useFocusOnRouteChange } from './useFocusOnRouteChange';

const mainId = 'main-content';
const sidebarWidth = 240;

export function AppShell() {
  const theme = useTheme();
  const isWide = useMediaQuery(theme.breakpoints.up('lg'), { noSsr: true });
  const mainRef = useRef<HTMLElement>(null);
  useFocusOnRouteChange(mainRef);

  return (
    <Box sx={{ display: 'flex', flexDirection: 'column', minHeight: '100vh' }}>
      <SkipLink targetId={mainId} targetRef={mainRef} />
      <AppBar position="static" color="transparent">
        <Toolbar sx={{ gap: 2, flexWrap: 'wrap' }}>
          {/* Widening unmounts the overlay, so it cannot come back open on narrowing. */}
          {!isWide && <NarrowNavigation mainRef={mainRef} width={sidebarWidth} />}
          <Typography component="p" variant="h6">
            FBO Manager
          </Typography>
          <SessionControls />
        </Toolbar>
      </AppBar>
      <Box sx={{ display: 'flex', flexGrow: 1 }}>
        {isWide && (
          <Box
            component="nav"
            aria-label="Main"
            sx={{ width: sidebarWidth, flexShrink: 0, borderRight: 1, borderColor: 'divider' }}
          >
            <NavigationList />
          </Box>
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
