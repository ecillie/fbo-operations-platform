import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { createMemoryRouter, type RouteObject } from 'react-router';
import { RouterProvider } from 'react-router/dom';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { AppTheme } from '../../shared';
import { findAxeViolations } from '../../shared/testing/axe';
import { stubWindowWidth } from '../../shared/testing/matchMedia';
import { routes } from '../router';
import { StubSession } from '../testing/StubSession';

const failure = 'fuel ledger exploded';

function Broken(): never {
  throw new Error(failure);
}

// The real route tree, with one route's element swapped for a component that throws.
function breakRoute(tree: RouteObject[], matches: (route: RouteObject) => boolean): RouteObject[] {
  return tree.map((route) => {
    if (matches(route)) {
      return { ...route, element: <Broken /> };
    }
    return route.children ? { ...route, children: breakRoute(route.children, matches) } : route;
  });
}

const brokenFuel = () => breakRoute(routes, (route) => route.path === '/fuel');
const brokenShell = () =>
  breakRoute(routes, (route) => Boolean(route.errorElement && route.element));

function renderAt(
  path: string,
  tree: RouteObject[] = routes,
  status: 'signed-in' | 'signed-out' = 'signed-in',
) {
  // A wide window, so the navigation is the permanent sidebar.
  stubWindowWidth(1280);
  const router = createMemoryRouter(tree, { initialEntries: [path] });
  return {
    router,
    user: userEvent.setup(),
    ...render(
      <StubSession status={status}>
        <AppTheme>
          <RouterProvider router={router} />
        </AppTheme>
      </StubSession>,
    ),
  };
}

const heading = (name: string) => screen.getByRole('heading', { level: 1, name });

// React and the router report caught errors to the console, which is expected here.
const silenceConsole = () => {
  vi.spyOn(console, 'error').mockImplementation(() => {});
  vi.spyOn(console, 'warn').mockImplementation(() => {});
};

const expectNoErrorText = () => {
  expect(document.body).not.toHaveTextContent(failure);
  expect(document.body).not.toHaveTextContent(/Error:|\bat \w+ \(/);
};

afterEach(() => {
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});

describe('boundaries', () => {
  it('shows not-found inside the shell for an unknown address, with a link back', async () => {
    const { user, router, baseElement } = renderAt('/no/such/page');

    expect(heading('Page not found')).toBeInTheDocument();
    expect(screen.getByRole('navigation', { name: 'Main' })).toBeInTheDocument();
    expect(document.title).toBe('Page not found - FBO Manager');
    await expect(findAxeViolations(baseElement)).resolves.toEqual([]);

    await user.click(screen.getByRole('link', { name: 'Back to operations' }));

    expect(router.state.location.pathname).toBe('/operations');
    expect(heading('Operations')).toHaveFocus();
  });

  it.each([
    ['/sign-in-required', 'Sign-in required', 'signed-out'],
    ['/forbidden', 'Access denied', 'signed-in'],
  ] as const)('shows the screen at %s and stays there', async (path, title, status) => {
    const { router, baseElement } = renderAt(path, routes, status);

    expect(heading(title)).toBeInTheDocument();
    expect(router.state.location.pathname).toBe(path);
    expect(document.title).toBe(`${title} - FBO Manager`);
    await expect(findAxeViolations(baseElement)).resolves.toEqual([]);
  });

  it('keeps the navigation working around a page that throws', async () => {
    silenceConsole();
    const { user, baseElement } = renderAt('/operations', brokenFuel());

    await user.click(screen.getByRole('link', { name: 'Fuel' }));

    expect(heading('Something went wrong')).toHaveFocus();
    expect(screen.getByRole('main')).toContainElement(heading('Something went wrong'));
    expectNoErrorText();
    await expect(findAxeViolations(baseElement)).resolves.toEqual([]);

    await user.click(screen.getByRole('link', { name: 'Services' }));

    expect(heading('Services')).toHaveFocus();
  });

  it('shows a full-page error when the shell fails', async () => {
    silenceConsole();
    const { baseElement } = renderAt('/operations', brokenShell());

    expect(heading('Something went wrong')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Reload FBO Manager' })).toHaveAttribute(
      'href',
      '/operations',
    );
    expect(screen.queryByRole('navigation')).not.toBeInTheDocument();
    expect(document.title).toBe('Something went wrong - FBO Manager');
    expectNoErrorText();
    await expect(findAxeViolations(baseElement)).resolves.toEqual([]);
  });
});
