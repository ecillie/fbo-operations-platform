import { onlineManager, QueryClientProvider } from '@tanstack/react-query';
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

const token = 'a'.repeat(64);
const meta = {
  requestId: '0198a6c1-2f31-7b0e-8a44-0242ac120002',
  timestamp: '2026-08-09T14:18:02.511Z',
};

const signedIn = (csrfToken = token) =>
  stubContractFetch('/api/v1/session', 'get', 200, {
    data: { workerId: '7', role: 'DISPATCHER', capabilities: ['OPERATIONS_READ'], csrfToken },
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

const answer = (status: number) => () =>
  Promise.resolve(new Response(null, { status, headers: { 'X-Request-Id': meta.requestId } }));

function renderGate(content: React.ReactNode, fetchStub: typeof fetch) {
  vi.stubGlobal('fetch', fetchStub);
  const queryClient = createQueryClient();
  const defaults = queryClient.getDefaultOptions();
  // The real retry rules, without their backoff.
  queryClient.setDefaultOptions({ ...defaults, queries: { ...defaults.queries, retryDelay: 0 } });
  return {
    user: userEvent.setup(),
    ...render(
      <QueryClientProvider client={queryClient}>
        <AppTheme>
          <SessionGate>{content}</SessionGate>
        </AppTheme>
      </QueryClientProvider>,
    ),
  };
}

function renderApp(fetchStub: typeof fetch, path = '/operations') {
  stubWindowWidth(1280);
  const router = createMemoryRouter(routes, { initialEntries: [path] });
  return { router, ...renderGate(<RouterProvider router={router} />, fetchStub) };
}

function Probe() {
  const { session, api, refresh } = useSession();
  return (
    <>
      <output>{JSON.stringify(session)}</output>
      <button onClick={() => void api.POST('/auth/logout').catch(() => {})}>Send</button>
      <button onClick={() => void refresh()}>Refresh</button>
    </>
  );
}

const shownSession = () => JSON.parse(screen.getByRole('status').textContent) as unknown;
const sentRequest = (fetchStub: ReturnType<typeof signedIn>, call: number) =>
  fetchStub.mock.calls[call][0] as Request;

afterEach(() => {
  vi.unstubAllGlobals();
  onlineManager.setOnline(true);
});

describe('SessionGate', () => {
  it('shows no page and no navigation while the session is being read', async () => {
    const { baseElement } = renderApp(() => new Promise<Response>(() => {}));

    expect(screen.getByRole('status')).toBeInTheDocument();
    expect(await screen.findByText('Loading FBO Manager')).toBeInTheDocument();
    expect(screen.queryByRole('navigation')).not.toBeInTheDocument();
    expect(screen.queryByRole('heading')).not.toBeInTheDocument();
    await expect(findAxeViolations(baseElement)).resolves.toEqual([]);
  });

  it('gives the signed-in session, without the CSRF token, to what it renders', async () => {
    renderGate(<Probe />, signedIn());

    await screen.findByRole('button', { name: 'Send' });

    expect(shownSession()).toEqual({
      status: 'signed-in',
      workerId: '7',
      role: 'DISPATCHER',
      capabilities: ['OPERATIONS_READ'],
    });
  });

  it('sends the CSRF token on an unsafe request and leaves browser storage empty', async () => {
    const fetchStub = signedIn();
    const { user } = renderGate(<Probe />, fetchStub);
    await screen.findByRole('button', { name: 'Send' });
    fetchStub.mockImplementationOnce(answer(204));

    await user.click(screen.getByRole('button', { name: 'Send' }));

    await waitFor(() => expect(fetchStub).toHaveBeenCalledTimes(2));
    expect(sentRequest(fetchStub, 1).method).toBe('POST');
    expect(sentRequest(fetchStub, 1).headers.get('X-CSRF-Token')).toBe(token);
    expect(window.localStorage).toHaveLength(0);
    expect(window.sessionStorage).toHaveLength(0);
    expect(document.cookie).toBe('');
  });

  it.each([
    ['a server error', answer(500)],
    ['a lost connection', () => Promise.reject(new TypeError('Failed to fetch'))],
    ['an answer without the envelope', () => Promise.resolve(Response.json({}))],
  ])('shows an announced unavailable screen after %s, and retries', async (_, failing) => {
    const fetchStub = signedIn();
    const succeed = fetchStub.getMockImplementation()!;
    fetchStub.mockImplementation(failing);
    const { user, baseElement } = renderApp(fetchStub);

    expect(await screen.findByRole('alert')).toHaveTextContent('Your session could not be checked');
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent(
      'FBO Manager is unavailable',
    );
    expect(screen.queryByRole('navigation')).not.toBeInTheDocument();
    await expect(findAxeViolations(baseElement)).resolves.toEqual([]);

    fetchStub.mockImplementation(succeed);
    await user.click(screen.getByRole('button', { name: 'Retry' }));

    expect(
      await screen.findByRole('heading', { level: 1, name: 'Operations' }),
    ).toBeInTheDocument();
    expect(screen.getByRole('navigation', { name: 'Main' })).toBeInTheDocument();
  });

  it('shows the unavailable screen, not endless loading, when the browser is offline', async () => {
    onlineManager.setOnline(false);
    renderApp(() => Promise.reject(new TypeError('Failed to fetch')));

    expect(await screen.findByRole('alert')).toBeInTheDocument();
  });

  it('is signed out after one 401 read, with the sign-in-required route reachable', async () => {
    const fetchStub = signedOut();
    const { router } = renderApp(fetchStub, '/sign-in-required?reason=failed');

    expect(
      await screen.findByRole('heading', { level: 1, name: 'Sign-in required' }),
    ).toBeInTheDocument();
    expect(router.state.location.search).toBe('?reason=failed');
    expect(screen.queryByText(/Your session could not be checked/)).not.toBeInTheDocument();
    expect(fetchStub).toHaveBeenCalledTimes(1);
  });

  it('keeps the session, and takes its new token, when a 401 came from a rotated cookie', async () => {
    const rotated = 'b'.repeat(64);
    const fetchStub = signedIn();
    const { user } = renderGate(<Probe />, fetchStub);
    await screen.findByRole('button', { name: 'Send' });
    fetchStub
      .mockImplementationOnce(answer(401))
      .mockImplementationOnce(answer(401))
      .mockImplementation(signedIn(rotated));

    await user.click(screen.getByRole('button', { name: 'Send' }));
    // The refused write, the re-read with the old cookie, and the read that confirms.
    await waitFor(() => expect(fetchStub).toHaveBeenCalledTimes(4));
    await act(() => new Promise((resolve) => setTimeout(resolve)));
    fetchStub.mockImplementationOnce(answer(204));
    await user.click(screen.getByRole('button', { name: 'Send' }));

    await waitFor(() => expect(fetchStub).toHaveBeenCalledTimes(5));
    expect(shownSession()).toMatchObject({ status: 'signed-in' });
    expect(sentRequest(fetchStub, 4).headers.get('X-CSRF-Token')).toBe(rotated);
  });

  it('is signed out when a refresh finds the session gone', async () => {
    const fetchStub = signedIn();
    const { user } = renderGate(<Probe />, fetchStub);
    await screen.findByRole('button', { name: 'Refresh' });
    fetchStub.mockImplementation(signedOut());

    await user.click(screen.getByRole('button', { name: 'Refresh' }));

    await waitFor(() => expect(shownSession()).toEqual({ status: 'signed-out', ended: true }));
  });

  it('keeps the signed-in app up when a later read fails', async () => {
    const fetchStub = signedIn();
    const { user } = renderGate(<Probe />, fetchStub);
    await screen.findByRole('button', { name: 'Refresh' });
    fetchStub.mockImplementation(answer(500));

    await user.click(screen.getByRole('button', { name: 'Refresh' }));

    await waitFor(() => expect(fetchStub).toHaveBeenCalledTimes(4));
    await act(() => new Promise((resolve) => setTimeout(resolve)));
    expect(shownSession()).toMatchObject({ status: 'signed-in' });
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  });
});
