import type { ReactNode } from 'react';
import { Navigate, type RouteObject } from 'react-router';

import type { Capability } from '../shared';
import { AirportSettingsRoute } from './AirportSettingsRoute';
import {
  ForbiddenPage,
  NotFoundPage,
  PageErrorPage,
  RootErrorPage,
  SignInRequiredPage,
} from './boundaries/BoundaryPages';
import { PlaceholderPage } from './PlaceholderPage';
import { RequireSession } from './session/RequireSession';
import { AppShell } from './shell/AppShell';
import { HomeRedirect } from './shell/HomeRedirect';
import { navigation } from './shell/navigation';
import { RequireCapability } from './shell/RequireCapability';
import { SessionCapabilities } from './shell/SessionCapabilities';

const airportSettingsPath = '/administration/airport-settings';

// What a section shows in place of the placeholder.
const sectionPages: Partial<Record<string, ReactNode>> = {
  '/administration': <Navigate to={airportSettingsPath} replace />,
};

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
            element: <AppShell />,
            errorElement: <RootErrorPage />,
            children: [
              {
                // Catches a page's errors below the shell, so the navigation stays usable.
                errorElement: <PageErrorPage />,
                children: [
                  ...navigation.map(({ path, label, capability }) => ({
                    path,
                    element: guarded(
                      sectionPages[path] ?? <PlaceholderPage title={label} />,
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
