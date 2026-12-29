import { act, fireEvent, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import type { createQueryClient } from '../../api';
import { findAxeViolations } from '../../shared/testing/axe';
import { contractResponse } from '../../shared/testing/contract';
import {
  contractHandler,
  networkFailureHandler,
  offContractHandler,
  receivedRequests,
  server,
} from '../../shared/testing/server';
import { csrfToken, refusal, requestId, sessionData } from '../../shared/testing/session';
import { renderServedRoutes } from '../testing/renderApp';

const sessionPath = '/api/v1/session';
const logoutPath = '/auth/logout';

const signedInBody = {
  data: { ...sessionData, role: 'FUEL_MANAGER', capabilities: ['OPERATIONS_READ'] },
  meta: { requestId, timestamp: '2026-08-09T14:18:02.511Z' },
};
const sessionGone = () =>
  contractHandler(sessionPath, 'get', 401, refusal(401, 'AUTHENTICATION_REQUIRED'));

const confirmed = () => contractHandler(logoutPath, 'post', 204);
const alreadySignedOut = () =>
  contractHandler(logoutPath, 'post', 401, refusal(401, 'AUTHENTICATION_REQUIRED'));
const refused = (status: 403 | 500, code: string) =>
  contractHandler(logoutPath, 'post', status, refusal(status, code));

const requestsBy = (method: 'GET' | 'POST') =>
  receivedRequests().filter((request) => request.method === method);
const reads = () => requestsBy('GET');
const logouts = () => requestsBy('POST');

/** The app, answering session reads and the logout from two separate handlers. */
async function renderApp({ width = 1280, logout = confirmed() } = {}) {
  server.use(contractHandler(sessionPath, 'get', 200, signedInBody), logout);
  const view = renderServedRoutes('/operations?tab=open', { width });
  await screen.findByRole('navigation', { name: 'Main' });
  const cache = view.pagesCache();
  cache.setQueryData(['customers'], ['cached']);
  return { ...view, cache };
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
    const { user, router, queryClient, pagesCache, cache, baseElement } = await renderApp({
      logout: logout(),
    });
    if (status === '401') {
      server.use(sessionGone());
    }

    await user.click(signOutButton());

    const heading = await signedOutHeading();
    await waitFor(() => expect(heading).toHaveFocus());
    expect(screen.getAllByRole('alert')).toHaveLength(1);
    expect(screen.getByRole('alert')).toHaveTextContent('identity provider may still have you');
    expect(screen.queryByText(/session ended/i)).not.toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Sign in' })).toHaveAttribute('href', '/auth/login');
    expect(router.state.location.search).toBe('');
    expect(screen.queryByRole('navigation')).not.toBeInTheDocument();
    await waitFor(() => expect(cache.getQueryData(['customers'])).toBeUndefined());
    expect(cache.getMutationCache().getAll()).toEqual([]);
    expect(pagesCache().getQueryData(['customers'])).toBeUndefined();
    expect(queryClient.getQueryData(['session'])).toBeNull();
    expect(logouts()[0].headers.get('X-CSRF-Token')).toBe(csrfToken);
    await expect(findAxeViolations(baseElement)).resolves.toEqual([]);
  });

  it('on 401 stays confirmed when the window regains focus during the confirming read', async () => {
    const { user } = await renderApp({ logout: alreadySignedOut() });
    const gone = contractResponse(sessionPath, 'get', 401, refusal(401, 'AUTHENTICATION_REQUIRED'));
    let answer = () => {};
    const held = new Promise<void>((resolve) => {
      answer = resolve;
    });
    const readsBefore = reads().length;
    // Written by hand to decide when the answer comes; the answer itself follows the contract.
    server.use(
      offContractHandler(sessionPath, 'get', async () => {
        await held;
        return gone();
      }),
    );

    await user.click(signOutButton());
    // The refusal's own re-read, then the one that confirms the sign-out.
    await waitFor(() => expect(reads()).toHaveLength(readsBefore + 2));
    act(() => {
      window.dispatchEvent(new Event('visibilitychange'));
    });
    await waitFor(() => expect(reads()).toHaveLength(readsBefore + 3));
    expect(screen.queryByText(/sign out did not work/i)).not.toBeInTheDocument();
    act(() => answer());

    await signedOutHeading();
    expect(screen.queryByText(/sign out did not work/i)).not.toBeInTheDocument();
    expect(screen.queryByText(/session ended/i)).not.toBeInTheDocument();
  });

  it('does not say "session ended" when a read finds no session before the answer', async () => {
    const { user, queryClient } = await renderApp();
    const loggedOut = contractResponse(logoutPath, 'post', 204);
    let answer = () => {};
    // Written by hand to decide when the answer comes; the answer itself follows the contract.
    server.use(
      offContractHandler(
        logoutPath,
        'post',
        () =>
          new Promise<Response>((resolve) => {
            answer = () => resolve(loggedOut());
          }),
      ),
      sessionGone(),
    );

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

  async function expectStillSignedIn(cache: ReturnType<typeof createQueryClient>) {
    expect(await screen.findByRole('alert')).toHaveTextContent(failed);
    expect(screen.getAllByRole('alert')).toHaveLength(1);
    expect(screen.getByRole('navigation', { name: 'Main' })).toBeInTheDocument();
    expect(cache.getQueryData(['customers'])).toEqual(['cached']);
    expect(signOutButton()).toBeEnabled();
  }

  it.each([
    ['network loss', () => networkFailureHandler(logoutPath, 'post')],
    ['403 origin', () => refused(403, 'CSRF_ORIGIN_DENIED')],
    ['403 token', () => refused(403, 'CSRF_TOKEN_INVALID')],
    ['500', () => refused(500, 'INTERNAL_ERROR')],
    ['401 with the session still there', alreadySignedOut],
  ])('stays signed in after %s, and retries', async (_name, logout) => {
    const { user, cache, baseElement } = await renderApp({ logout: logout() });

    await user.click(signOutButton());

    await expectStillSignedIn(cache);
    await expect(findAxeViolations(baseElement)).resolves.toEqual([]);

    server.use(confirmed());
    await user.click(screen.getByRole('button', { name: 'Retry' }));

    await signedOutHeading();
    expect(logouts()).toHaveLength(2);
  });

  it('stays signed in when no answer comes in time', async () => {
    const { cache } = await renderApp();
    // No answer at all, so only the client's own time limit can end the request.
    server.use(offContractHandler(logoutPath, 'post', () => new Promise<Response>(() => {})));
    vi.useFakeTimers();

    fireEvent.click(signOutButton());
    await act(() => vi.advanceTimersByTimeAsync(30_000));
    vi.useRealTimers();

    await expectStillSignedIn(cache);
  });
});
