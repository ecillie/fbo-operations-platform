import { QueryClientProvider } from '@tanstack/react-query';
import { createBrowserRouter } from 'react-router';
import { RouterProvider } from 'react-router/dom';

import { createQueryClient } from '../api';
import { AppTheme } from '../shared';
import { routes } from './router';
import { SessionGate } from './session/SessionGate';

// Created here so that importing `routes` does not start a browser router.
const router = createBrowserRouter(routes);
const queryClient = createQueryClient();

export function App() {
  return (
    <QueryClientProvider client={queryClient}>
      <AppTheme>
        <SessionGate>
          <RouterProvider router={router} />
        </SessionGate>
      </AppTheme>
    </QueryClientProvider>
  );
}
