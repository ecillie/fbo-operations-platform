import { onlineManager } from '@tanstack/react-query';
import { act, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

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
import {
  renderServedGate as renderGate,
  renderServedRoutes as renderApp,
} from '../testing/renderApp';
import { useSession } from './session';

const sessionPath = '/api/v1/session';
const logoutPath = '/auth/logout';

const signedInBody = (token: string) => ({
  data: { ...sessionData, role: 'DISPATCHER', capabilities: ['OPERATIONS_READ'], csrfToken: token },
  meta: { requestId, timestamp: '2026-08-09T14:18:02.511Z' },
});
const signedIn = (token = csrfToken) =>
  contractHandler(sessionPath, 'get', 200, signedInBody(token));
const signedOut = () =>
  contractHandler(sessionPath, 'get', 401, refusal(401, 'AUTHENTICATION_REQUIRED'));
const loggedOut = () =>
  contractHandler(logoutPath, 'post', 204, undefined, { 'X-Request-Id': requestId });

// Off the contract on purpose: a status with no body at all, where the API would send its envelope.
const bare = (status: number) =>
  new Response(null, { status, headers: { 'X-Request-Id': requestId } });
const bareSession = (status: number) => offContractHandler(sessionPath, 'get', () => bare(status));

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
const sentRequest = (call: number) => receivedRequests()[call];

afterEach(() => {
  // The window width stub.
  vi.unstubAllGlobals();
  onlineManager.setOnline(true);
});

describe('SessionGate', () => {
  it('shows no page and no navigation while the session is being read', async () => {
    server.use(offContractHandler(sessionPath, 'get', () => new Promise<Response>(() => {})));
    const { baseElement } = renderApp();

    expect(screen.getByRole('status')).toBeInTheDocument();
    expect(await screen.findByText('Loading FBO Manager')).toBeInTheDocument();
    expect(screen.queryByRole('navigation')).not.toBeInTheDocument();
    expect(screen.queryByRole('heading')).not.toBeInTheDocument();
    await expect(findAxeViolations(baseElement)).resolves.toEqual([]);
  });

  it('gives the signed-in session, without the CSRF token, to what it renders', async () => {
    server.use(signedIn());
    renderGate(<Probe />);

    await screen.findByRole('button', { name: 'Send' });

    expect(shownSession()).toEqual({
      status: 'signed-in',
      workerId: '7',
      role: 'DISPATCHER',
      capabilities: ['OPERATIONS_READ'],
      airportTimezone: 'UTC',
    });
  });

  it('sends the CSRF token on an unsafe request and leaves browser storage empty', async () => {
    server.use(signedIn(), loggedOut());
    const { user } = renderGate(<Probe />);
    await screen.findByRole('button', { name: 'Send' });

    await user.click(screen.getByRole('button', { name: 'Send' }));

    await waitFor(() => expect(receivedRequests()).toHaveLength(2));
    expect(sentRequest(1).method).toBe('POST');
    expect(sentRequest(1).headers.get('X-CSRF-Token')).toBe(csrfToken);
    expect(window.localStorage).toHaveLength(0);
    expect(window.sessionStorage).toHaveLength(0);
    expect(document.cookie).toBe('');
  });

  it.each([
    ['a server error', bareSession(500)],
    ['a lost connection', networkFailureHandler(sessionPath, 'get')],
    // Off the contract on purpose.
    [
      'an answer without the envelope',
      offContractHandler(sessionPath, 'get', () => Response.json({})),
    ],
  ])('shows an announced unavailable screen after %s, and retries', async (_, failing) => {
    server.use(failing);
    const { user, baseElement } = renderApp();

    expect(await screen.findByRole('alert')).toHaveTextContent('Your session could not be checked');
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent(
      'FBO Manager is unavailable',
    );
    expect(screen.queryByRole('navigation')).not.toBeInTheDocument();
    await expect(findAxeViolations(baseElement)).resolves.toEqual([]);

    server.use(signedIn());
    await user.click(screen.getByRole('button', { name: 'Retry' }));

    expect(
      await screen.findByRole('heading', { level: 1, name: 'Operations' }),
    ).toBeInTheDocument();
    expect(screen.getByRole('navigation', { name: 'Main' })).toBeInTheDocument();
  });

  it('shows the unavailable screen, not endless loading, when the browser is offline', async () => {
    onlineManager.setOnline(false);
    server.use(networkFailureHandler(sessionPath, 'get'));
    renderApp();

    expect(await screen.findByRole('alert')).toBeInTheDocument();
  });

  it('is signed out after one 401 read, with the sign-in-required route reachable', async () => {
    server.use(signedOut());
    const { router } = renderApp('/sign-in-required?reason=failed');

    expect(
      await screen.findByRole('heading', { level: 1, name: 'Sign-in required' }),
    ).toBeInTheDocument();
    expect(router.state.location.search).toBe('?reason=failed');
    expect(screen.queryByText(/Your session could not be checked/)).not.toBeInTheDocument();
    expect(receivedRequests()).toHaveLength(1);
  });

  it('keeps the session, and takes its new token, when a 401 came from a rotated cookie', async () => {
    const rotated = 'b'.repeat(64);
    server.use(signedIn());
    const { user } = renderGate(<Probe />);
    await screen.findByRole('button', { name: 'Send' });
    // The write is refused, and so is the first re-read, which still carries the old cookie.
    const rotatedRead = contractResponse(sessionPath, 'get', 200, signedInBody(rotated));
    let oldCookie = true;
    server.use(
      offContractHandler(logoutPath, 'post', () => bare(401)),
      offContractHandler(sessionPath, 'get', () => {
        const answer = oldCookie ? bare(401) : rotatedRead();
        oldCookie = false;
        return answer;
      }),
    );

    await user.click(screen.getByRole('button', { name: 'Send' }));
    // The refused write, the re-read with the old cookie, and the read that confirms.
    await waitFor(() => expect(receivedRequests()).toHaveLength(4));
    await act(() => new Promise((resolve) => setTimeout(resolve)));
    server.use(loggedOut());
    await user.click(screen.getByRole('button', { name: 'Send' }));

    await waitFor(() => expect(receivedRequests()).toHaveLength(5));
    expect(shownSession()).toMatchObject({ status: 'signed-in' });
    expect(sentRequest(4).headers.get('X-CSRF-Token')).toBe(rotated);
  });

  it('is signed out when a refresh finds the session gone', async () => {
    server.use(signedIn());
    const { user } = renderGate(<Probe />);
    await screen.findByRole('button', { name: 'Refresh' });
    server.use(signedOut());

    await user.click(screen.getByRole('button', { name: 'Refresh' }));

    await waitFor(() => expect(shownSession()).toEqual({ status: 'signed-out', reason: 'ended' }));
  });

  it('keeps the signed-in app up when a later read fails', async () => {
    server.use(signedIn());
    const { user } = renderGate(<Probe />);
    await screen.findByRole('button', { name: 'Refresh' });
    server.use(bareSession(500));

    await user.click(screen.getByRole('button', { name: 'Refresh' }));

    await waitFor(() => expect(receivedRequests()).toHaveLength(4));
    await act(() => new Promise((resolve) => setTimeout(resolve)));
    expect(shownSession()).toMatchObject({ status: 'signed-in' });
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  });
});
