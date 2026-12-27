import type { RouteObject } from 'react-router';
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
                  ...navigation.map(({ path, label, capability }) => {
                    const page = <PlaceholderPage title={label} />;
                    return {
                      path,
                      element: capability ? (
                        <RequireCapability capability={capability}>{page}</RequireCapability>
                      ) : (
                        page
                      ),
                    };
                  }),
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
