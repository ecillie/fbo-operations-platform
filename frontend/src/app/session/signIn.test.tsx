import { QueryClientProvider } from '@tanstack/react-query';
import { render, screen, waitFor } from '@testing-library/react';
import { createMemoryRouter } from 'react-router';
import { RouterProvider } from 'react-router/dom';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { createQueryClient } from '../../api';
import { AppTheme } from '../../shared';
import { findAxeViolations } from '../../shared/testing/axe';
import { stubContractFetch } from '../../shared/testing/contract';
import { stubWindowWidth } from '../../shared/testing/matchMedia';
import { routes } from '../router';
import { navigation } from '../shell/navigation';
import { SessionGate } from './SessionGate';
import { localRoute } from './signIn';

const meta = {
  requestId: '0198a6c1-2f31-7b0e-8a44-0242ac120002',
  timestamp: '2026-08-09T14:18:02.511Z',
};

const signedIn = () =>
  stubContractFetch('/api/v1/session', 'get', 200, {
    data: { workerId: '7', role: 'VIEWER', capabilities: [], csrfToken: 'a'.repeat(64) },
    meta,
  });

const signedOut = () =>
  stubContractFetch('/api/v1/session', 'get', 401, {
    error: {
      status: 401,
      code: 'AUTHENTICATION_REQUIRED',
      message: 'Authentication is required',
      requestId: meta.requestId,
      timestamp: meta.timestamp,
      retryable: false,
    },
  });

function renderApp(path: string, fetchStub = signedOut()) {
  vi.stubGlobal('fetch', fetchStub);
  stubWindowWidth(1280);
  const router = createMemoryRouter(routes, { initialEntries: [path] });
  return {
    router,
    ...render(
      <QueryClientProvider client={createQueryClient()}>
        <AppTheme>
          <SessionGate>
            <RouterProvider router={router} />
          </SessionGate>
        </AppTheme>
      </QueryClientProvider>,
    ),
  };
}

const signInScreen = () => screen.findByRole('heading', { level: 1, name: 'Sign-in required' });
const signInLink = () => screen.getByRole('link', { name: 'Sign in' });

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('signed out', () => {
  it.each([...navigation.map(({ path }) => path), '/forbidden', '/no/such/page'])(
    'shows only the sign-in screen at %s',
    async (path) => {
      const fetchStub = signedOut();
      const { router } = renderApp(path, fetchStub);

      await signInScreen();

      expect(router.state.location.pathname).toBe('/sign-in-required');
      expect(new URLSearchParams(router.state.location.search).get('returnTo')).toBe(path);
      expect(screen.queryByRole('navigation')).not.toBeInTheDocument();
      expect(screen.queryByRole('banner')).not.toBeInTheDocument();
      expect(screen.queryByText('There is nothing here yet.')).not.toBeInTheDocument();
      // Nothing but the session read: the visitor is not sent to the provider.
      expect(fetchStub).toHaveBeenCalledTimes(1);
    },
  );

  it.each([
    ['/customers?tab=open&page=2', '%2Fcustomers%3Ftab%3Dopen%26page%3D2'],
    ['/customers/a%20b?q=x+y', '%2Fcustomers%2Fa%2520b%3Fq%3Dx%2By'],
    ['/', '%2Foperations'],
  ])('starts sign-in from %s with that route as returnTo', async (path, encoded) => {
    const { baseElement } = renderApp(path);

    await signInScreen();

    expect(signInLink()).toHaveAttribute('href', `/auth/login?returnTo=${encoded}`);
    expect(screen.getByRole('main')).toContainElement(signInLink());
    await expect(findAxeViolations(baseElement)).resolves.toEqual([]);
  });

  it.each([
    ['failed', 'Sign-in did not succeed'],
    ['unavailable', 'Sign-in is unavailable right now'],
  ])('says why when the reason is %s', async (reason, message) => {
    const { baseElement } = renderApp(`/sign-in-required?reason=${reason}`);

    await signInScreen();

    expect(screen.getByRole('alert')).toHaveTextContent(message);
    expect(signInLink()).toHaveAttribute('href', '/auth/login');
    await expect(findAxeViolations(baseElement)).resolves.toEqual([]);
  });

  it.each([
    '/sign-in-required',
    '/sign-in-required?reason=other',
    '/sign-in-required?reason=constructor',
  ])('shows the plain screen at %s', async (path) => {
    renderApp(path);

    await signInScreen();

    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    expect(signInLink()).toHaveAttribute('href', '/auth/login');
  });

  it('leaves an absolute returnTo out of the sign-in address', async () => {
    renderApp('/sign-in-required?returnTo=https%3A%2F%2Fevil.example%2F');

    await signInScreen();

    expect(signInLink()).toHaveAttribute('href', '/auth/login');
  });
});

describe('signed in', () => {
  it.each([
    ['/sign-in-required', '/operations'],
    ['/sign-in-required?reason=failed', '/operations'],
    ['/sign-in-required?returnTo=%2Ffuel%3Fday%3D1', '/fuel?day=1'],
    ['/sign-in-required?returnTo=%2F%2Fevil.example', '/operations'],
  ])('leaves %s for %s', async (path, destination) => {
    const { router } = renderApp(path, signedIn());

    await waitFor(() => {
      const { pathname, search } = router.state.location;
      expect(pathname + search).toBe(destination);
    });
    expect(await screen.findByRole('navigation', { name: 'Main' })).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'Sign in' })).not.toBeInTheDocument();
  });
});

describe('localRoute', () => {
  it.each(['/', '/fuel', '/a/b?c=%20&d=//e'])('accepts %s', (route) => {
    expect(localRoute(route)).toBe(route);
  });

  it.each([
    null,
    '',
    'fuel',
    'https://evil.example/',
    '//evil.example',
    '/\\evil.example',
    '/a b',
    '/a\n',
    '/café',
  ])('refuses %j', (value) => {
    expect(localRoute(value)).toBeUndefined();
  });

  it('accepts 512 characters and refuses 513', () => {
    const longest = `/${'a'.repeat(511)}`;
    expect(localRoute(longest)).toBe(longest);
    expect(localRoute(`${longest}a`)).toBeUndefined();
  });
});
