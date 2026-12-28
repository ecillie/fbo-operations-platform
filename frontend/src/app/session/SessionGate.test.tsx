import { onlineManager } from '@tanstack/react-query';
import { act, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { findAxeViolations } from '../../shared/testing/axe';
import {
  csrfToken,
  requestId,
  signedInRead,
  signedOutRead as signedOut,
} from '../../shared/testing/session';
import { renderGate, renderRoutes as renderApp } from '../testing/renderApp';
import { useSession } from './session';

const signedIn = (token = csrfToken) =>
  signedInRead({ role: 'DISPATCHER', capabilities: ['OPERATIONS_READ'], csrfToken: token });

const answer = (status: number) => () =>
  Promise.resolve(new Response(null, { status, headers: { 'X-Request-Id': requestId } }));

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
    expect(sentRequest(fetchStub, 1).headers.get('X-CSRF-Token')).toBe(csrfToken);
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

    await waitFor(() => expect(shownSession()).toEqual({ status: 'signed-out', reason: 'ended' }));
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
