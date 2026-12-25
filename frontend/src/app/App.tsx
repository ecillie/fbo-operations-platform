import { createBrowserRouter } from 'react-router';
import { RouterProvider } from 'react-router/dom';
import { AppTheme } from '../shared';
import { routes } from './router';

// Created here so that importing `routes` does not start a browser router.
const router = createBrowserRouter(routes);

export function App() {
  return (
    <AppTheme>
      <RouterProvider router={router} />
    </AppTheme>
  );
}
