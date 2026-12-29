import { type QueryClient, QueryClientProvider, useQueryClient } from '@tanstack/react-query';
import { render } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { type ReactNode, useEffect } from 'react';
import { createMemoryRouter } from 'react-router';
import { RouterProvider } from 'react-router/dom';

import { createQueryClient } from '../../api';
import { AppTheme } from '../../shared';
import { stubWindowWidth } from '../../shared/testing/matchMedia';
import { routes } from '../router';
import { SessionGate } from '../session/SessionGate';

// Reports the cache that whatever is below the gate reads and writes.
function CacheProbe({ onCache }: { onCache: (cache: QueryClient) => void }) {
  const cache = useQueryClient();
  useEffect(() => onCache(cache), [cache, onCache]);
  return null;
}

/**
 * The session gate around `content`, reading through the MSW server's handlers. `queryClient` holds
 * the session, and `pagesCache` answers the cache the gate gives to `content` at the time of the
 * call.
 */
export function renderServedGate(content: ReactNode) {
  const queryClient = createQueryClient();
  const defaults = queryClient.getDefaultOptions();
  // The real retry rules, without their backoff.
  queryClient.setDefaultOptions({ ...defaults, queries: { ...defaults.queries, retryDelay: 0 } });
  let latest: QueryClient | undefined;
  const onCache = (cache: QueryClient) => {
    latest = cache;
  };
  const pagesCache = () => {
    if (!latest) {
      throw new Error('Nothing is rendered below the gate yet');
    }
    return latest;
  };
  return {
    queryClient,
    pagesCache,
    user: userEvent.setup(),
    ...render(
      <QueryClientProvider client={queryClient}>
        <AppTheme>
          <SessionGate>
            <CacheProbe onCache={onCache} />
            {content}
          </SessionGate>
        </AppTheme>
      </QueryClientProvider>,
    ),
  };
}

interface RoutesOptions {
  width?: number;
  beside?: ReactNode;
}

/** The gate around the app's routes, with `beside` rendered next to them. */
export function renderServedRoutes(
  path = '/operations',
  { width = 1280, beside }: RoutesOptions = {},
) {
  stubWindowWidth(width);
  const router = createMemoryRouter(routes, { initialEntries: [path] });
  const view = renderServedGate(
    <>
      {beside}
      <RouterProvider router={router} />
    </>,
  );
  return { router, ...view };
}
