import { QueryClientProvider } from '@tanstack/react-query';
import { render } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { ReactNode } from 'react';
import { createMemoryRouter } from 'react-router';
import { RouterProvider } from 'react-router/dom';
import { vi } from 'vitest';

import { createQueryClient } from '../../api';
import { AppTheme } from '../../shared';
import { stubWindowWidth } from '../../shared/testing/matchMedia';
import { routes } from '../router';
import { SessionGate } from '../session/SessionGate';

/** The session gate around `content`, reading through `fetchStub`. */
export function renderGate(content: ReactNode, fetchStub: typeof fetch) {
  vi.stubGlobal('fetch', fetchStub);
  const queryClient = createQueryClient();
  const defaults = queryClient.getDefaultOptions();
  // The real retry rules, without their backoff.
  queryClient.setDefaultOptions({ ...defaults, queries: { ...defaults.queries, retryDelay: 0 } });
  return {
    queryClient,
    user: userEvent.setup(),
    ...render(
      <QueryClientProvider client={queryClient}>
        <AppTheme>
          <SessionGate>{content}</SessionGate>
        </AppTheme>
      </QueryClientProvider>,
    ),
  };
}

/** The gate around the app's routes, with `beside` rendered next to them. */
export function renderRoutes(
  fetchStub: typeof fetch,
  path = '/operations',
  { width = 1280, beside }: { width?: number; beside?: ReactNode } = {},
) {
  stubWindowWidth(width);
  const router = createMemoryRouter(routes, { initialEntries: [path] });
  const view = renderGate(
    <>
      {beside}
      <RouterProvider router={router} />
    </>,
    fetchStub,
  );
  return { router, ...view };
}

/** A fetch that answers session reads and writes from two separate stubs. */
export const splitFetch = (reads: typeof fetch, writes: typeof fetch) =>
  vi.fn<typeof fetch>((input, init) =>
    (input as Request).method === 'GET' ? reads(input, init) : writes(input, init),
  );
