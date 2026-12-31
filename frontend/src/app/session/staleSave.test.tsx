import { act, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { settingsResponse } from '../../shared/testing/airportSettings';
import { contractResponse } from '../../shared/testing/contract';
import {
  contractHandler,
  offContractHandler,
  receivedRequests,
  server,
} from '../../shared/testing/server';
import { csrfToken, refusal, requestId, sessionData } from '../../shared/testing/session';
import { renderServedRoutes } from '../testing/renderApp';

const sessionPath = '/api/v1/session';
const settingsPath = '/api/v1/airport-settings';
const freshToken = 'b'.repeat(64);
const capabilities = ['ADMINISTRATION_READ', 'ADMINISTRATION_WRITE'];

const signedIn = (fields: { workerId?: string; role: string; csrfToken?: string }) =>
  contractHandler(sessionPath, 'get', 200, {
    data: { ...sessionData, capabilities, ...fields },
    meta: { requestId, timestamp: '2026-08-09T14:18:02.511Z' },
  });
const refusedSave = () =>
  contractHandler(settingsPath, 'put', 403, refusal(403, 'CSRF_TOKEN_INVALID'));

const requestsTo = (path: string, method: string) =>
  receivedRequests().filter(
    (request) => request.method === method && new URL(request.url).pathname === path,
  );
const sessionReads = () => requestsTo(sessionPath, 'GET');
const saves = () => requestsTo(settingsPath, 'PUT');

const settle = () => act(() => new Promise((resolve) => setTimeout(resolve)));
const focusWindow = () =>
  act(() => {
    window.dispatchEvent(new Event('focus'));
    return Promise.resolve();
  });

async function save(user: ReturnType<typeof renderServedRoutes>['user']) {
  await user.click(await screen.findByRole('button', { name: 'Edit' }));
  await user.type(
    await screen.findByRole('textbox', { name: /Reason for the change/ }),
    'Test save',
  );
  await user.click(screen.getByRole('button', { name: 'Save' }));
  await settle();
}

/** Worker 7 saves on the airport settings screen, and the refusal waits for `refuse`. */
async function renderPendingSave() {
  let release = () => {};
  const held = new Promise<void>((resolve) => {
    release = resolve;
  });
  // Off the contract only to decide when the answer comes. The answer itself is checked.
  const respond = contractResponse(settingsPath, 'put', 403, refusal(403, 'CSRF_TOKEN_INVALID'));
  server.use(
    signedIn({ role: 'ADMINISTRATOR' }),
    contractHandler(settingsPath, 'get', 200, settingsResponse),
    offContractHandler(settingsPath, 'put', async () => {
      await held;
      return respond();
    }),
  );
  const view = renderServedRoutes('/administration/airport-settings');

  await save(view.user);
  await waitFor(() => expect(saves()).toHaveLength(1));
  expect(saves()[0].headers.get('X-CSRF-Token')).toBe(csrfToken);

  // Returns once the refusal has made the API client read the session again, and that read is done.
  const refuse = async () => {
    const reads = sessionReads().length;
    release();
    await waitFor(() => {
      expect(sessionReads()).toHaveLength(reads + 1);
      expect(view.queryClient.isFetching()).toBe(0);
    });
    await settle();
    await settle();
  };
  return { ...view, refuse };
}

afterEach(() => {
  // The window width stub.
  vi.unstubAllGlobals();
});

describe('a settings save refused for a stale CSRF token', () => {
  it('tells the worker who sent it that it was not saved', async () => {
    const { refuse } = await renderPendingSave();
    server.use(signedIn({ role: 'ADMINISTRATOR', csrfToken: freshToken }));

    await refuse();

    expect(await screen.findByText('Your change was not saved. Try again.')).toBeInTheDocument();
    expect(sessionReads()).toHaveLength(2);
  });

  it('tells nothing to another worker who signed in while it was in flight', async () => {
    const { refuse } = await renderPendingSave();
    server.use(signedIn({ workerId: '8', role: 'DISPATCHER', csrfToken: freshToken }));
    await focusWindow();
    expect(await screen.findByText('Dispatcher')).toBeInTheDocument();
    expect(sessionReads()).toHaveLength(2);

    await refuse();

    // The refusal reached the API client, which read the session again.
    expect(sessionReads()).toHaveLength(3);
    expect(saves()).toHaveLength(1);
    expect(screen.queryByText('Your change was not saved. Try again.')).not.toBeInTheDocument();
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  });

  it("keeps the warning of another worker's own refused save", async () => {
    const { user, refuse } = await renderPendingSave();
    server.use(signedIn({ workerId: '8', role: 'DISPATCHER', csrfToken: freshToken }));
    await focusWindow();
    expect(await screen.findByText('Dispatcher')).toBeInTheDocument();
    server.use(refusedSave());
    await save(user);
    expect(await screen.findByText('Your change was not saved. Try again.')).toBeInTheDocument();
    expect(sessionReads()).toHaveLength(3);

    await refuse();

    expect(sessionReads()).toHaveLength(4);
    expect(screen.getByText('Your change was not saved. Try again.')).toBeInTheDocument();
  });

  it("keeps a worker's warning when another worker dismisses theirs", async () => {
    const { user, refuse } = await renderPendingSave();
    server.use(signedIn({ workerId: '8', role: 'DISPATCHER', csrfToken: freshToken }));
    await focusWindow();
    expect(await screen.findByText('Dispatcher')).toBeInTheDocument();
    server.use(refusedSave());
    await save(user);
    await screen.findByText('Your change was not saved. Try again.');
    await refuse();

    await user.click(screen.getByRole('button', { name: 'Close' }));
    expect(screen.queryByText('Your change was not saved. Try again.')).not.toBeInTheDocument();

    server.use(signedIn({ role: 'ADMINISTRATOR', csrfToken: freshToken }));
    await focusWindow();

    expect(await screen.findByText('Your change was not saved. Try again.')).toBeInTheDocument();
  });
});
