import { act, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { settingsResponse } from '../../shared/testing/airportSettings';
import { stubContractFetch } from '../../shared/testing/contract';
import { csrfToken, refusal, signedInRead } from '../../shared/testing/session';
import { renderRoutes, splitFetch } from '../testing/renderApp';

const freshToken = 'b'.repeat(64);
const capabilities = ['ADMINISTRATION_READ', 'ADMINISTRATION_WRITE'];

const settle = () => act(() => new Promise((resolve) => setTimeout(resolve)));
const focusWindow = () =>
  act(() => {
    window.dispatchEvent(new Event('focus'));
    return Promise.resolve();
  });

async function save(user: ReturnType<typeof renderRoutes>['user']) {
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
  const session = signedInRead({ role: 'ADMINISTRATOR', capabilities });
  const settings = stubContractFetch('/api/v1/airport-settings', 'get', 200, settingsResponse);
  const reads = vi.fn<typeof fetch>((input, init) =>
    new URL((input as Request).url).pathname === '/api/v1/session'
      ? session(input, init)
      : settings(input, init),
  );
  const refused = stubContractFetch(
    '/api/v1/airport-settings',
    'put',
    403,
    refusal(403, 'CSRF_TOKEN_INVALID'),
  );
  let release = () => {};
  const held = new Promise<void>((resolve) => {
    release = resolve;
  });
  const saves = vi.fn<typeof fetch>(async (input, init) => {
    await held;
    return refused(input, init);
  });
  const view = renderRoutes(splitFetch(reads, saves), '/administration/airport-settings');

  await save(view.user);
  expect(saves).toHaveBeenCalledTimes(1);
  expect((saves.mock.calls[0][0] as Request).headers.get('X-CSRF-Token')).toBe(csrfToken);

  const refuse = async () => {
    release();
    await settle();
    await settle();
  };
  return { ...view, session, saves, refused, refuse };
}

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('a settings save refused for a stale CSRF token', () => {
  it('tells the worker who sent it that it was not saved', async () => {
    const { session, refuse } = await renderPendingSave();
    session.mockImplementation(
      signedInRead({ role: 'ADMINISTRATOR', capabilities, csrfToken: freshToken }),
    );

    await refuse();

    expect(await screen.findByText('Your change was not saved. Try again.')).toBeInTheDocument();
    expect(session).toHaveBeenCalledTimes(2);
  });

  it('tells nothing to another worker who signed in while it was in flight', async () => {
    const { session, saves, refuse } = await renderPendingSave();
    session.mockImplementation(
      signedInRead({ workerId: '8', role: 'DISPATCHER', capabilities, csrfToken: freshToken }),
    );
    await focusWindow();
    expect(await screen.findByText('Dispatcher')).toBeInTheDocument();
    expect(session).toHaveBeenCalledTimes(2);

    await refuse();

    // The refusal reached the API client, which read the session again.
    expect(session).toHaveBeenCalledTimes(3);
    expect(saves).toHaveBeenCalledTimes(1);
    expect(screen.queryByText('Your change was not saved. Try again.')).not.toBeInTheDocument();
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  });

  it("keeps the warning of another worker's own refused save", async () => {
    const { user, session, saves, refused, refuse } = await renderPendingSave();
    session.mockImplementation(
      signedInRead({ workerId: '8', role: 'DISPATCHER', capabilities, csrfToken: freshToken }),
    );
    await focusWindow();
    expect(await screen.findByText('Dispatcher')).toBeInTheDocument();
    saves.mockImplementation(refused);
    await save(user);
    expect(await screen.findByText('Your change was not saved. Try again.')).toBeInTheDocument();
    expect(session).toHaveBeenCalledTimes(3);

    await refuse();

    expect(session).toHaveBeenCalledTimes(4);
    expect(screen.getByText('Your change was not saved. Try again.')).toBeInTheDocument();
  });

  it("keeps a worker's warning when another worker dismisses theirs", async () => {
    const { user, session, saves, refused, refuse } = await renderPendingSave();
    session.mockImplementation(
      signedInRead({ workerId: '8', role: 'DISPATCHER', capabilities, csrfToken: freshToken }),
    );
    await focusWindow();
    expect(await screen.findByText('Dispatcher')).toBeInTheDocument();
    saves.mockImplementation(refused);
    await save(user);
    await refuse();

    await user.click(screen.getByRole('button', { name: 'Close' }));
    expect(screen.queryByText('Your change was not saved. Try again.')).not.toBeInTheDocument();

    session.mockImplementation(
      signedInRead({ role: 'ADMINISTRATOR', capabilities, csrfToken: freshToken }),
    );
    await focusWindow();

    expect(await screen.findByText('Your change was not saved. Try again.')).toBeInTheDocument();
  });
});
