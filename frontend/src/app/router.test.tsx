import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { ComponentProps } from 'react';
import { createMemoryRouter } from 'react-router';
import { RouterProvider } from 'react-router/dom';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { stubWindowWidth } from '../shared/testing/matchMedia';
import { settingsResponse } from '../shared/testing/airportSettings';
import { contractHandler, receivedRequests, server } from '../shared/testing/server';
import { requestId, sessionData } from '../shared/testing/session';
import { App } from './App';
import { routes } from './router';
import { navigation } from './shell/navigation';
import { renderServedRoutes } from './testing/renderApp';
import { StubSession } from './testing/StubSession';

type Capabilities = ComponentProps<typeof StubSession>['capabilities'];

function renderAt(path: string, capabilities?: Capabilities) {
  const router = createMemoryRouter(routes, { initialEntries: [path] });
  return {
    router,
    user: userEvent.setup(),
    ...render(
      <StubSession status="signed-in" capabilities={capabilities}>
        <RouterProvider router={router} />
      </StubSession>,
    ),
  };
}

const heading = (name: string) => screen.getByRole('heading', { level: 1, name });

// Administration has a screen of its own, which reads from the API.
const placeholders = navigation.filter(({ path }) => path !== '/administration');

const signedIn = (capabilities: string[]) =>
  contractHandler('/api/v1/session', 'get', 200, {
    data: { ...sessionData, capabilities },
    meta: { requestId, timestamp: '2026-08-09T14:18:02.511Z' },
  });

/** A signed-in worker with `capabilities`, on an airport that is set up. */
const serveAirport = (capabilities: string[]) =>
  server.use(
    signedIn(capabilities),
    contractHandler('/api/v1/airport-settings', 'get', 200, settingsResponse),
  );

afterEach(() => {
  // The window width stub.
  vi.unstubAllGlobals();
});

describe('routes', () => {
  it.each(placeholders)('shows the $label placeholder at $path', ({ path, label }) => {
    stubWindowWidth(1280);
    renderAt(path);

    expect(heading(label)).toBeInTheDocument();
    expect(screen.getByText('There is nothing here yet.')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: label })).toHaveAttribute('aria-current', 'page');
    expect(document.title).toBe(`${label} - FBO Manager`);
  });

  it('opens the root address on operations, in the path and not the hash', async () => {
    server.use(signedIn(['OPERATIONS_READ']));
    render(<App />);

    expect(await screen.findByRole('heading', { level: 1, name: 'Operations' })).not.toHaveFocus();
    expect(window.location.pathname).toBe('/operations');
    expect(window.location.hash).toBe('');
  });

  it('leaves focus alone on the first page so the skip link stays first', async () => {
    stubWindowWidth(1280);
    const { user } = renderAt('/');
    await screen.findByRole('heading', { level: 1, name: 'Operations' });

    await user.tab();

    expect(screen.getByRole('link', { name: 'Skip to main content' })).toHaveFocus();
  });

  it('focuses the new heading and renames the tab after navigating, including back', async () => {
    stubWindowWidth(1280);
    const { router, user } = renderAt('/operations');

    await user.click(screen.getByRole('link', { name: 'Fuel' }));

    await waitFor(() => {
      expect(heading('Fuel')).toHaveFocus();
      expect(document.title).toBe('Fuel - FBO Manager');
    });

    await router.navigate(-1);

    await waitFor(() => {
      expect(heading('Operations')).toHaveFocus();
      expect(document.title).toBe('Operations - FBO Manager');
    });
  });

  it('focuses the new heading after a link is chosen in the narrow-screen overlay', async () => {
    const { user } = renderAt('/operations');
    await user.click(screen.getByRole('button', { name: 'Menu' }));

    await user.click(screen.getByRole('link', { name: 'Parking' }));

    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    await waitFor(() => expect(heading('Parking')).toHaveFocus());
  });
});

const gated = navigation.filter(({ capability }) => capability);

const linkLabels = () =>
  within(screen.getByRole('navigation', { name: 'Main' }))
    .getAllByRole('link')
    .map((link) => link.textContent);

describe('capabilities', () => {
  it.each(gated)(
    'leaves $label out of the navigation and forbids $path without its capability',
    ({ path, label, capability }) => {
      stubWindowWidth(1280);
      const others = gated.flatMap((section) =>
        section.capability && section.capability !== capability ? [section.capability] : [],
      );
      const { router } = renderAt(path, others);

      expect(heading('Access denied')).toBeInTheDocument();
      expect(router.state.location.pathname).toBe(path);
      expect(screen.queryByText('There is nothing here yet.')).not.toBeInTheDocument();
      expect(linkLabels()).toEqual(
        navigation.filter((section) => section.label !== label).map((section) => section.label),
      );
    },
  );

  it('shows Customers to a worker with no capability, in both navigations', async () => {
    const { user } = renderAt('/customers', []);

    expect(heading('Customers')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Menu' }));

    expect(linkLabels()).toEqual(['Customers']);
  });

  it('leaves an unreadable section out of the narrow navigation', async () => {
    const { user } = renderAt('/customers', ['FUEL_READ']);

    await user.click(screen.getByRole('button', { name: 'Menu' }));

    expect(linkLabels()).toEqual(['Customers', 'Fuel']);
  });

  it.each([
    [['OPERATIONS_READ', 'AIRCRAFT_READ'], 'Operations'],
    [['AIRCRAFT_READ'], 'Aircraft'],
    [['FUEL_READ'], 'Customers'],
  ] as const)('opens the root address, for %j, on %s', async (capabilities, title) => {
    stubWindowWidth(1280);
    renderAt('/', [...capabilities]);

    expect(await screen.findByRole('heading', { level: 1, name: title })).toBeInTheDocument();
  });
});

describe('administration', () => {
  const settingsPath = '/administration/airport-settings';

  it('opens on the airport settings, and Back leaves in one step', async () => {
    serveAirport(['ADMINISTRATION_READ']);
    const { router, user } = renderServedRoutes('/customers');
    await screen.findByRole('heading', { level: 1, name: 'Customers' });

    await user.click(screen.getByRole('link', { name: 'Administration' }));

    expect(await screen.findByText('KSYN')).toBeInTheDocument();
    expect(router.state.location.pathname).toBe(settingsPath);
    expect(heading('Airport settings')).toHaveFocus();
    expect(screen.getByRole('link', { name: 'Administration' })).toHaveAttribute(
      'aria-current',
      'page',
    );

    await router.navigate(-1);

    await waitFor(() => expect(router.state.location.pathname).toBe('/customers'));
  });

  it('leaves focus alone on a direct load, and still moves it from the menu later', async () => {
    serveAirport(['ADMINISTRATION_READ']);
    const { router, user } = renderServedRoutes('/administration');
    expect(await screen.findByText('KSYN')).toBeInTheDocument();
    expect(router.state.location.pathname).toBe(settingsPath);
    // Replaced, so Back does not return to the redirect.
    expect(router.state.historyAction).toBe('REPLACE');

    await user.tab();

    const skipLink = screen.getByRole('link', { name: 'Skip to main content' });
    expect(skipLink).toHaveFocus();

    await user.click(screen.getByRole('link', { name: 'Customers' }));
    await waitFor(() => expect(heading('Customers')).toHaveFocus());
    await user.click(screen.getByRole('link', { name: 'Administration' }));

    await waitFor(() => expect(heading('Airport settings')).toHaveFocus());
    // The same shell throughout: choosing Administration did not remount it.
    expect(skipLink).toBeInTheDocument();
  });

  it('forbids the airport settings without administration read', async () => {
    serveAirport(['OPERATIONS_READ']);
    const { router } = renderServedRoutes(settingsPath);

    expect(
      await screen.findByRole('heading', { level: 1, name: 'Access denied' }),
    ).toBeInTheDocument();
    expect(router.state.location.pathname).toBe(settingsPath);
    expect(receivedRequests()).toHaveLength(1);
  });
});
