import { type ReactNode, useState } from 'react';
import { Navigate, type RouteObject, useMatch } from 'react-router';

import { type Capability, useCan } from '../shared';
import { AirportSettingsRoute } from './AirportSettingsRoute';
import {
  ForbiddenPage,
  NotFoundPage,
  PageErrorPage,
  RootErrorPage,
  SignInRequiredPage,
} from './boundaries/BoundaryPages';
import { ParkingRoutes } from './ParkingRoutes';
import { PlaceholderPage } from './PlaceholderPage';
import { RequireSession } from './session/RequireSession';
import { AppShell } from './shell/AppShell';
import { HomeRedirect } from './shell/HomeRedirect';
import { navigation } from './shell/navigation';
import { RequireCapability } from './shell/RequireCapability';
import { SessionCapabilities } from './shell/SessionCapabilities';
import { VisitRoutes } from './VisitRoutes';

const airportSettingsPath = '/administration/airport-settings';

// The sections with pages of their own at the addresses below theirs.
const sectionRoutes: Partial<Record<string, ReactNode>> = {
  '/parking': <ParkingRoutes />,
  '/visits': <VisitRoutes />,
};

// What a section shows in place of the placeholder.
const sectionPages: Partial<Record<string, ReactNode>> = {
  '/administration': <Navigate to={airportSettingsPath} replace />,
};

/**
 * The shell, except on a first load of the administration address: that redirects before the shell
 * mounts, so the shell does not take it for a navigation that should move focus. Once shown, the
 * shell stays mounted, and choosing Administration in its menu redirects inside it.
 */
function ShellAfterRedirect() {
  const onAdministration = useMatch('/administration') !== null;
  const canAdminister = useCan()('ADMINISTRATION_READ');
  const [shellShown, setShellShown] = useState(false);

  if (!shellShown) {
    if (onAdministration && canAdminister) {
      return <Navigate to={airportSettingsPath} replace />;
    }
    setShellShown(true);
  }
  return <AppShell />;
}

const guarded = (page: ReactNode, capability?: Capability) =>
  capability ? <RequireCapability capability={capability}>{page}</RequireCapability> : page;

export const routes: RouteObject[] = [
  // Outside the shell, so the shell first mounts on the destination and does not take the
  // redirect for a navigation that should move focus.
  { path: '/', element: <HomeRedirect /> },
  { path: '/sign-in-required', element: <SignInRequiredPage />, errorElement: <RootErrorPage /> },
  {
    element: <RequireSession />,
    children: [
      {
        element: <SessionCapabilities />,
        children: [
          {
            element: <ShellAfterRedirect />,
            errorElement: <RootErrorPage />,
            children: [
              {
                // Catches a page's errors below the shell, so the navigation stays usable.
                errorElement: <PageErrorPage />,
                children: [
                  ...navigation.map(({ path, label, capability }) => ({
                    // With the splat, the section's own address and every address below it.
                    path: path in sectionRoutes ? `${path}/*` : path,
                    element: guarded(
                      sectionRoutes[path] ?? sectionPages[path] ?? (
                        <PlaceholderPage title={label} />
                      ),
                      capability,
                    ),
                  })),
                  {
                    path: airportSettingsPath,
                    element: guarded(<AirportSettingsRoute />, 'ADMINISTRATION_READ'),
                  },
                  { path: '/forbidden', element: <ForbiddenPage /> },
                  { path: '*', element: <NotFoundPage /> },
                ],
              },
            ],
          },
        ],
      },
    ],
  },
];
