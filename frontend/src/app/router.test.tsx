import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { createMemoryRouter } from 'react-router';
import { RouterProvider } from 'react-router/dom';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { stubContractFetch } from '../shared/testing/contract';
import { stubWindowWidth } from '../shared/testing/matchMedia';
import { App } from './App';
import { routes } from './router';
import { StubSession } from './session/StubSession';
import { navigation } from './shell/navigation';

function renderAt(path: string) {
  const router = createMemoryRouter(routes, { initialEntries: [path] });
  return {
    router,
    user: userEvent.setup(),
    ...render(
      <StubSession status="signed-in">
        <RouterProvider router={router} />
      </StubSession>,
    ),
  };
}

const heading = (name: string) => screen.getByRole('heading', { level: 1, name });

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('routes', () => {
  it.each(navigation)('shows the $label placeholder at $path', ({ path, label }) => {
    stubWindowWidth(1280);
    renderAt(path);

    expect(heading(label)).toBeInTheDocument();
    expect(screen.getByText('There is nothing here yet.')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: label })).toHaveAttribute('aria-current', 'page');
    expect(document.title).toBe(`${label} - FBO Manager`);
  });

  it('opens the root address on operations, in the path and not the hash', async () => {
    vi.stubGlobal(
      'fetch',
      stubContractFetch('/api/v1/session', 'get', 200, {
        data: { workerId: '1', role: 'VIEWER', capabilities: [], csrfToken: 'a'.repeat(64) },
        meta: {
          requestId: '0198a6c1-2f31-7b0e-8a44-0242ac120002',
          timestamp: '2026-08-09T14:18:02.511Z',
        },
      }),
    );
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
