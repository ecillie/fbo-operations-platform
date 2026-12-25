import { createBrowserRouter } from 'react-router';
import { RouterProvider } from 'react-router/dom';
import { routes } from './router';

// Created here so that importing `routes` does not start a browser router.
const router = createBrowserRouter(routes);

export function App() {
  return <RouterProvider router={router} />;
}
