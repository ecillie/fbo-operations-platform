import type { RouteObject } from 'react-router';
import { PlaceholderPage } from './PlaceholderPage';
import { AppShell } from './shell/AppShell';

export const routes: RouteObject[] = [
  { element: <AppShell />, children: [{ path: '/', element: <PlaceholderPage /> }] },
];
