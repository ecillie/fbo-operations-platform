import { replace, type RouteObject } from 'react-router';
import { PlaceholderPage } from './PlaceholderPage';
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
  {
    element: <AppShell />,
    children: navigation.map(({ path, label }) => ({
      path,
      element: <PlaceholderPage title={label} />,
    })),
  },
];
