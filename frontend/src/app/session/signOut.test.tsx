import { QueryClientProvider } from '@tanstack/react-query';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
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
import { SessionGate } from './SessionGate';

const token = 'a'.repeat(64);
const meta = {
  requestId: '0198a6c1-2f31-7b0e-8a44-0242ac120002',
  timestamp: '2026-08-09T14:18:02.511Z',
};

const signedIn = (csrfToken = token) =>
  stubContractFetch('/api/v1/session', 'get', 200, {
    data: {
      workerId: '7',
      role: 'FUEL_MANAGER',
      capabilities: ['OPERATIONS_READ'],
      csrfToken,
    },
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

const sessionGone = () =>
  stubContractFetch('/api/v1/session', 'get', 401, refusal(401, 'AUTHENTICATION_REQUIRED'));

const confirmed = () => stubContractFetch('/auth/logout', 'post', 204);
const alreadySignedOut = () =>
  stubContractFetch('/auth/logout', 'post', 401, refusal(401, 'AUTHENTICATION_REQUIRED'));
const refused = (status: 403 | 500, code: string) =>
  stubContractFetch('/auth/logout', 'post', status, refusal(status, code));

/** The app, answering session reads and the logout from two separate stubs. */
async function renderApp({ width = 1280, logout = confirmed() } = {}) {
  const reads = signedIn();
  const logouts = logout;
  const fetchStub = vi.fn<typeof fetch>((input, init) =>
    (input as Request).method === 'GET' ? reads(input, init) : logouts(input, init),
  );
  vi.stubGlobal('fetch', fetchStub);
  stubWindowWidth(width);
  const router = createMemoryRouter(routes, { initialEntries: ['/operations?tab=open'] });
  const queryClient = createQueryClient();
  const view = render(
    <QueryClientProvider client={queryClient}>
      <AppTheme>
        <SessionGate>
          <RouterProvider router={router} />
        </SessionGate>
      </AppTheme>
    </QueryClientProvider>,
  );
  await screen.findByRole('navigation', { name: 'Main' });
  queryClient.setQueryData(['customers'], ['cached']);
  return { ...view, router, queryClient, reads, logouts, user: userEvent.setup() };
}

const signOutButton = () => screen.getByRole('button', { name: 'Sign out' });
const signedOutHeading = () => screen.findByRole('heading', { level: 1, name: 'Signed out' });

afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

describe('the header', () => {
  it.each([390, 1280])('shows the role and a Sign out button at %ipx', async (width) => {
    const { baseElement } = await renderApp({ width });

    expect(screen.getByRole('banner')).toHaveTextContent('Fuel manager');
    expect(screen.getByRole('banner')).toContainElement(signOutButton());
    await expect(findAxeViolations(baseElement)).resolves.toEqual([]);
  });
});

describe('a confirmed sign-out', () => {
  it.each([
    ['204', confirmed],
    ['401', alreadySignedOut],
  ])('on %s clears the session and cached data', async (status, logout) => {
    const { user, router, queryClient, reads, logouts, baseElement } = await renderApp({
      logout: logout(),
    });
    if (status === '401') {
      reads.mockImplementation(sessionGone());
    }

    await user.click(signOutButton());

    await signedOutHeading();
    expect(screen.getAllByRole('alert')).toHaveLength(1);
    expect(screen.getByRole('alert')).toHaveTextContent('identity provider may still have you');
    expect(screen.queryByText(/session ended/i)).not.toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Sign in' })).toHaveAttribute('href', '/auth/login');
    expect(router.state.location.search).toBe('');
    expect(screen.queryByRole('navigation')).not.toBeInTheDocument();
    await waitFor(() => expect(queryClient.getQueryData(['customers'])).toBeUndefined());
    expect(queryClient.getMutationCache().getAll()).toEqual([]);
    expect(queryClient.getQueryData(['session'])).toBeNull();
    expect((logouts.mock.calls[0][0] as Request).headers.get('X-CSRF-Token')).toBe(token);
    await expect(findAxeViolations(baseElement)).resolves.toEqual([]);
  });

  it('on 401 stays confirmed when the window regains focus during the confirming read', async () => {
    const { user, reads } = await renderApp({ logout: alreadySignedOut() });
    const gone = sessionGone();
    let answer = () => {};
    const held = new Promise<void>((resolve) => {
      answer = resolve;
    });
    reads.mockClear();
    reads.mockImplementation(async (input, init) => {
      await held;
      return gone(input, init);
    });

    await user.click(signOutButton());
    // The refusal's own re-read, then the one that confirms the sign-out.
    await waitFor(() => expect(reads).toHaveBeenCalledTimes(2));
    act(() => {
      window.dispatchEvent(new Event('visibilitychange'));
    });
    await waitFor(() => expect(reads).toHaveBeenCalledTimes(3));
    expect(screen.queryByText(/sign out did not work/i)).not.toBeInTheDocument();
    act(() => answer());

    await signedOutHeading();
    expect(screen.queryByText(/sign out did not work/i)).not.toBeInTheDocument();
    expect(screen.queryByText(/session ended/i)).not.toBeInTheDocument();
  });

  it('does not say "session ended" when a read finds no session before the answer', async () => {
    const { user, queryClient, reads, logouts } = await renderApp();
    let answer = () => {};
    logouts.mockImplementation(
      () =>
        new Promise((resolve) => {
          answer = () => resolve(new Response(null, { status: 204 }));
        }),
    );
    reads.mockImplementation(sessionGone());

    await user.click(signOutButton());
    await act(() => queryClient.refetchQueries({ queryKey: ['session'] }));
    await signedOutHeading();
    act(() => answer());

    await signedOutHeading();
    expect(screen.queryByText(/session ended/i)).not.toBeInTheDocument();
  });
});

describe('a sign-out the server does not confirm', () => {
  const failed = 'Sign out did not work. You are still signed in.';

  async function expectStillSignedIn(queryClient: ReturnType<typeof createQueryClient>) {
    expect(await screen.findByRole('alert')).toHaveTextContent(failed);
    expect(screen.getAllByRole('alert')).toHaveLength(1);
    expect(screen.getByRole('navigation', { name: 'Main' })).toBeInTheDocument();
    expect(queryClient.getQueryData(['customers'])).toEqual(['cached']);
    expect(signOutButton()).toBeEnabled();
  }

  it.each([
    ['network loss', () => vi.fn<typeof fetch>(() => Promise.reject(new TypeError('offline')))],
    ['403 origin', () => refused(403, 'CSRF_ORIGIN_DENIED')],
    ['403 token', () => refused(403, 'CSRF_TOKEN_INVALID')],
    ['500', () => refused(500, 'INTERNAL_ERROR')],
    ['401 with the session still there', alreadySignedOut],
  ])('stays signed in after %s, and retries', async (_name, logout) => {
    const { user, queryClient, logouts, baseElement } = await renderApp({ logout: logout() });

    await user.click(signOutButton());

    await expectStillSignedIn(queryClient);
    await expect(findAxeViolations(baseElement)).resolves.toEqual([]);

    logouts.mockImplementation(confirmed());
    await user.click(screen.getByRole('button', { name: 'Retry' }));

    await signedOutHeading();
    expect(logouts).toHaveBeenCalledTimes(2);
  });

  it('stays signed in when no answer comes in time', async () => {
    const { queryClient, logouts } = await renderApp();
    logouts.mockImplementation(
      (input) =>
        new Promise((_resolve, reject) => {
          const { signal } = input as Request;
          signal.addEventListener('abort', () => reject(signal.reason as Error));
        }),
    );
    vi.useFakeTimers();

    fireEvent.click(signOutButton());
    await act(() => vi.advanceTimersByTimeAsync(30_000));
    vi.useRealTimers();

    await expectStillSignedIn(queryClient);
  });
});
