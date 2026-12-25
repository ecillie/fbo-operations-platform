import { act, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { createMemoryRouter } from 'react-router';
import { RouterProvider } from 'react-router/dom';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { AppTheme } from '../../shared';
import { findAxeViolations } from '../../shared/testing/axe';
import { PageHeading } from '../PlaceholderPage';
import { AppShell } from './AppShell';
import { navigation } from './navigation';

// jsdom has no layout, so width queries are answered from a pretend window width.
function setWindowWidth(width: number) {
  vi.stubGlobal('matchMedia', (query: string) => ({
    matches: width >= Number(/min-width:\s*([\d.]+)px/.exec(query)?.[1] ?? Infinity),
    media: query,
    addEventListener: () => {},
    removeEventListener: () => {},
  }));
}

function renderShell() {
  const router = createMemoryRouter(
    [
      {
        element: <AppShell />,
        children: [
          { path: '/', element: <h1>Home</h1> },
          { path: '/parking', element: <PageHeading title="Parking page" /> },
          { path: '/fuel', element: <h1>Fuel page</h1> },
        ],
      },
    ],
    { initialEntries: ['/'] },
  );
  return {
    user: userEvent.setup(),
    ...render(
      <AppTheme>
        <RouterProvider router={router} />
      </AppTheme>,
    ),
  };
}

function renderShellAt(width: number) {
  setWindowWidth(width);
  return renderShell();
}

const menuButton = () => screen.getByRole('button', { name: 'Menu' });

const linkLabels = () =>
  within(screen.getByRole('navigation', { name: 'Main' }))
    .getAllByRole('link')
    .map((link) => link.textContent);

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('AppShell', () => {
  it('shows a permanent sidebar and no menu button at 1200px', () => {
    renderShellAt(1200);

    expect(linkLabels()).toEqual(navigation.map(({ label }) => label));
    expect(screen.queryByRole('button', { name: 'Menu' })).not.toBeInTheDocument();
  });

  it('keeps the links in a named overlay below 1200px', async () => {
    const { user } = renderShellAt(1199);

    expect(screen.queryByRole('link', { name: 'Parking' })).not.toBeInTheDocument();
    await user.click(menuButton());

    expect(screen.getByRole('dialog', { name: 'Navigation' })).toBeInTheDocument();
    expect(linkLabels()).toEqual(navigation.map(({ label }) => label));
  });

  it.each([
    ['Escape', '{Escape}'],
    ['the Close button', null],
  ])('returns focus to the menu button after closing with %s', async (_name, key) => {
    const { user } = renderShellAt(390);
    await user.click(menuButton());

    if (key) {
      await user.keyboard(key);
    } else {
      await user.click(screen.getByRole('button', { name: 'Close' }));
    }

    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    expect(menuButton()).toHaveFocus();
  });

  it('closes the overlay and focuses the page after a link is chosen', async () => {
    const { user } = renderShellAt(390);
    await user.click(menuButton());

    await user.click(screen.getByRole('link', { name: 'Parking' }));

    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    await waitFor(() =>
      expect(screen.getByRole('heading', { name: 'Parking page' })).toHaveFocus(),
    );
  });

  it('focuses the main content when the new page has no focusable heading', async () => {
    const { user } = renderShellAt(390);
    await user.click(menuButton());

    await user.click(screen.getByRole('link', { name: 'Fuel' }));

    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    await waitFor(() => expect(screen.getByRole('main')).toHaveFocus());
  });

  it('does not reopen the overlay after the window widens and narrows', async () => {
    const listeners = new Set<() => void>();
    let width = 390;
    vi.stubGlobal('matchMedia', (query: string) => ({
      get matches() {
        return width >= 1200;
      },
      media: query,
      addEventListener: (_type: string, listener: () => void) => listeners.add(listener),
      removeEventListener: (_type: string, listener: () => void) => listeners.delete(listener),
    }));
    const { user } = renderShell();
    await user.click(menuButton());

    for (const next of [1280, 390]) {
      act(() => {
        width = next;
        listeners.forEach((listener) => listener());
      });
    }

    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });

  it('moves focus to the main content from a skip link on the first Tab', async () => {
    const { user } = renderShellAt(1280);

    await user.tab();
    expect(screen.getByRole('link', { name: 'Skip to main content' })).toHaveFocus();
    await user.keyboard('{Enter}');

    expect(screen.getByRole('main')).toHaveFocus();
  });

  it('marks the current page in the navigation', async () => {
    const { user } = renderShellAt(1280);

    await user.click(screen.getByRole('link', { name: 'Parking' }));

    expect(screen.getByRole('link', { name: 'Parking' })).toHaveAttribute('aria-current', 'page');
  });

  it.each([390, 1280])('has its landmarks and no axe violations at %ipx', async (width) => {
    const { baseElement } = renderShellAt(width);

    expect(screen.getByRole('banner')).toBeInTheDocument();
    expect(screen.getByRole('navigation', { name: 'Main' })).toBeInTheDocument();
    expect(screen.getByRole('main')).toBeInTheDocument();
    await expect(findAxeViolations(baseElement)).resolves.toEqual([]);
  });

  it('has no axe violations with the overlay open', async () => {
    const { user, baseElement } = renderShellAt(390);

    await user.click(menuButton());

    await expect(findAxeViolations(baseElement)).resolves.toEqual([]);
  });
});
