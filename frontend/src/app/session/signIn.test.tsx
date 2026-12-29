import { screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { findAxeViolations } from '../../shared/testing/axe';
import { contractHandler, receivedRequests, server } from '../../shared/testing/server';
import { refusal, requestId, sessionData } from '../../shared/testing/session';
import { navigation } from '../shell/navigation';
import { renderServedRoutes } from '../testing/renderApp';
import { localRoute } from './signIn';

const sessionPath = '/api/v1/session';
const signedIn = () =>
  contractHandler(sessionPath, 'get', 200, {
    data: sessionData,
    meta: { requestId, timestamp: '2026-08-09T14:18:02.511Z' },
  });
const signedOut = () =>
  contractHandler(sessionPath, 'get', 401, refusal(401, 'AUTHENTICATION_REQUIRED'));

const renderApp = (path: string, session = signedOut()) => {
  server.use(session);
  return renderServedRoutes(path);
};

const signInScreen = () => screen.findByRole('heading', { level: 1, name: 'Sign-in required' });
const signInLink = () => screen.getByRole('link', { name: 'Sign in' });

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('signed out', () => {
  it.each([...navigation.map(({ path }) => path), '/forbidden', '/no/such/page'])(
    'shows only the sign-in screen at %s',
    async (path) => {
      const { router } = renderApp(path);

      await signInScreen();

      expect(router.state.location.pathname).toBe('/sign-in-required');
      expect(new URLSearchParams(router.state.location.search).get('returnTo')).toBe(path);
      expect(screen.queryByRole('navigation')).not.toBeInTheDocument();
      expect(screen.queryByRole('banner')).not.toBeInTheDocument();
      expect(screen.queryByText('There is nothing here yet.')).not.toBeInTheDocument();
      // Nothing but the session read: the visitor is not sent to the provider.
      expect(receivedRequests()).toHaveLength(1);
    },
  );

  it.each([
    ['/customers?tab=open&page=2', '%2Fcustomers%3Ftab%3Dopen%26page%3D2'],
    ['/customers/a%20b?q=x+y', '%2Fcustomers%2Fa%2520b%3Fq%3Dx%2By'],
    ['/', '%2F'],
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
    // This worker has no capability, so the first section they can read is Customers.
    ['/sign-in-required', '/customers'],
    ['/sign-in-required?reason=failed', '/customers'],
    ['/sign-in-required?returnTo=%2Ffuel%3Fday%3D1', '/fuel?day=1'],
    ['/sign-in-required?returnTo=%2F%2Fevil.example', '/customers'],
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
