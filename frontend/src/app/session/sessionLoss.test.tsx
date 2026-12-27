import { QueryClientProvider } from '@tanstack/react-query';
import { act, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { createMemoryRouter } from 'react-router';
import { RouterProvider } from 'react-router/dom';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { createQueryClient } from '../../api';
import { AppTheme } from '../../shared';
import { findAxeViolations } from '../../shared/testing/axe';
import { stubContractFetch } from '../../shared/testing/contract';
import { stubWindowWidth } from '../../shared/testing/matchMedia';
import { routes } from '../router';
import { useSession } from './session';
import { SessionGate } from './SessionGate';

const meta = {
  requestId: '0198a6c1-2f31-7b0e-8a44-0242ac120002',
  timestamp: '2026-08-09T14:18:02.511Z',
};

const signedIn = (csrfToken = 'a'.repeat(64)) =>
  stubContractFetch('/api/v1/session', 'get', 200, {
    data: { workerId: '7', role: 'VIEWER', capabilities: [], csrfToken },
    meta,
  });

const refusal = (status: number, code: string) => ({
  error: {
    status,
    code,
    message: 'The request was refused',
    requestId: meta.requestId,
    timestamp: meta.timestamp,
    retryable: false,
  },
});

const signedOut = () =>
  stubContractFetch('/api/v1/session', 'get', 401, refusal(401, 'AUTHENTICATION_REQUIRED'));

const refusedSave = (code: string) =>
  stubContractFetch('/api/v1/airport-settings', 'put', 403, refusal(403, code));

// Stands in for a page that saves: the placeholder pages send nothing yet.
function Save() {
  const { api } = useSession();
  const body = {
    icaoCode: 'KTEB',
    name: 'Teterboro',
    iataCode: null,
    timezone: 'America/New_York',
    reason: 'Test save',
  };
  return (
    <button onClick={() => void api.PUT('/api/v1/airport-settings', { body }).catch(() => {})}>
      Save
    </button>
  );
}

/** The app with a save button, answering session reads and saves from two separate stubs. */
async function renderApp(path = '/operations') {
  const reads = signedIn();
  const saves = refusedSave('CSRF_TOKEN_INVALID');
  const fetchStub = vi.fn<typeof fetch>((input, init) =>
    (input as Request).method === 'GET' ? reads(input, init) : saves(input, init),
  );
  vi.stubGlobal('fetch', fetchStub);
  stubWindowWidth(1280);
  const router = createMemoryRouter(routes, { initialEntries: [path] });
  const queryClient = createQueryClient();
  const view = render(
    <QueryClientProvider client={queryClient}>
      <AppTheme>
        <SessionGate>
          <Save />
          <RouterProvider router={router} />
        </SessionGate>
      </AppTheme>
    </QueryClientProvider>,
  );
  await screen.findByRole('navigation', { name: 'Main' });
  return { ...view, router, queryClient, reads, saves, user: userEvent.setup() };
}

const save = () => screen.getByRole('button', { name: 'Save' });
const settle = () => act(() => new Promise((resolve) => setTimeout(resolve)));

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('a session lost mid-work', () => {
  it('clears cached data and shows one "session ended" message on the sign-in screen', async () => {
    const { user, router, queryClient, reads, saves, baseElement } =
      await renderApp('/customers?tab=open');
    queryClient.setQueryData(['customers'], ['cached']);
    reads.mockImplementation(signedOut());
    saves.mockImplementation(
      stubContractFetch(
        '/api/v1/airport-settings',
        'put',
        401,
        refusal(401, 'AUTHENTICATION_REQUIRED'),
      ),
    );

    await user.click(save());

    expect(
      await screen.findByRole('heading', { level: 1, name: 'Sign-in required' }),
    ).toBeInTheDocument();
    expect(screen.getAllByRole('alert')).toHaveLength(1);
    expect(screen.getByRole('alert')).toHaveTextContent('Your session ended');
    expect(new URLSearchParams(router.state.location.search).get('returnTo')).toBe(
      '/customers?tab=open',
    );
    expect(screen.queryByRole('navigation')).not.toBeInTheDocument();
    await waitFor(() => expect(queryClient.getQueryData(['customers'])).toBeUndefined());
    expect(queryClient.getMutationCache().getAll()).toEqual([]);
    expect(queryClient.getQueryData(['session'])).toBeNull();
    await expect(findAxeViolations(baseElement)).resolves.toEqual([]);
  });

  it('keeps the app and its cached data when the re-read finds the session', async () => {
    const { user, queryClient, reads, saves } = await renderApp();
    queryClient.setQueryData(['customers'], ['cached']);
    saves.mockImplementation(
      stubContractFetch(
        '/api/v1/airport-settings',
        'put',
        401,
        refusal(401, 'AUTHENTICATION_REQUIRED'),
      ),
    );

    await user.click(save());
    await waitFor(() => expect(reads).toHaveBeenCalledTimes(2));
    await settle();

    expect(screen.getByRole('navigation', { name: 'Main' })).toBeInTheDocument();
    expect(queryClient.getQueryData(['customers'])).toEqual(['cached']);
  });
});

describe('a save refused for a stale CSRF token', () => {
  it('reads the session again, says to try again, and does not resend', async () => {
    const fresh = 'b'.repeat(64);
    const { user, reads, saves, baseElement } = await renderApp();
    reads.mockImplementation(signedIn(fresh));

    await user.click(save());

    expect(await screen.findByRole('alert')).toHaveTextContent(
      'Your change was not saved. Try again.',
    );
    await settle();
    expect(reads).toHaveBeenCalledTimes(2);
    expect(saves).toHaveBeenCalledTimes(1);
    await expect(findAxeViolations(baseElement)).resolves.toEqual([]);

    await user.click(screen.getByRole('button', { name: 'Close' }));
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    await user.click(save());

    expect(await screen.findByRole('alert')).toBeInTheDocument();
    expect((saves.mock.calls[1][0] as Request).headers.get('X-CSRF-Token')).toBe(fresh);
  });

  it('says nothing about other refusals', async () => {
    const { user, reads, saves } = await renderApp();
    saves.mockImplementation(refusedSave('ACCESS_DENIED'));

    await user.click(save());
    await waitFor(() => expect(saves).toHaveBeenCalledTimes(1));
    await settle();

    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    expect(reads).toHaveBeenCalledTimes(1);
  });
});
