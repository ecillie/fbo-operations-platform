import { replace, type RouteObject } from 'react-router';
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
import { navigation } from './shell/navigation';

export const routes: RouteObject[] = [
  // Outside the shell, so the shell first mounts on the destination and does not take the
  // redirect for a navigation that should move focus.
  {
    path: '/',
    loader: () => replace('/operations'),
    element: <></>,
    hydrateFallbackElement: <></>,
  },
  { path: '/sign-in-required', element: <SignInRequiredPage />, errorElement: <RootErrorPage /> },
  {
    element: <RequireSession />,
    children: [
      {
        element: <AppShell />,
        errorElement: <RootErrorPage />,
        children: [
          {
            // Catches a page's errors below the shell, so the navigation stays usable.
            errorElement: <PageErrorPage />,
            children: [
              ...navigation.map(({ path, label }) => ({
                path,
                element: <PlaceholderPage title={label} />,
              })),
              { path: '/forbidden', element: <ForbiddenPage /> },
              { path: '*', element: <NotFoundPage /> },
            ],
          },
        ],
      },
    ],
  },
];
