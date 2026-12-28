import { QueryClientProvider, useQueryClient } from '@tanstack/react-query';
import { act, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { useState } from 'react';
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

const signedIn = (csrfToken = 'a'.repeat(64), capabilities: string[] = []) =>
  stubContractFetch('/api/v1/session', 'get', 200, {
    data: { workerId: '7', role: 'VIEWER', capabilities, csrfToken },
    meta,
  });

const otherWorker = () =>
  stubContractFetch('/api/v1/session', 'get', 200, {
    data: { workerId: '8', role: 'DISPATCHER', capabilities: [], csrfToken: 'b'.repeat(64) },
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

// Stands in for a page with local state, and records what is cached when each worker's page renders.
function Page({ renders }: { renders: [string, unknown][] }) {
  const { session } = useSession();
  const queryClient = useQueryClient();
  const [draft, setDraft] = useState('');
  if (session.status === 'signed-in') {
    renders.push([session.workerId, queryClient.getQueryData(['customers'])]);
  }
  return (
    <section aria-label="Page">
      <input aria-label="Draft" value={draft} onChange={(e) => setDraft(e.target.value)} />
    </section>
  );
}

/** The app with a save button, answering session reads and saves from two separate stubs. */
async function renderApp(path = '/operations', capabilities: string[] = []) {
  const reads = signedIn(undefined, capabilities);
  const saves = refusedSave('CSRF_TOKEN_INVALID');
  const fetchStub = vi.fn<typeof fetch>((input, init) =>
    (input as Request).method === 'GET' ? reads(input, init) : saves(input, init),
  );
  vi.stubGlobal('fetch', fetchStub);
  stubWindowWidth(1280);
  const router = createMemoryRouter(routes, { initialEntries: [path] });
  const queryClient = createQueryClient();
  const renders: [string, unknown][] = [];
  const view = render(
    <QueryClientProvider client={queryClient}>
      <AppTheme>
        <SessionGate>
          <Save />
          <Page renders={renders} />
          <RouterProvider router={router} />
        </SessionGate>
      </AppTheme>
    </QueryClientProvider>,
  );
  await screen.findByRole('navigation', { name: 'Main' });
  return { ...view, router, queryClient, reads, saves, renders, user: userEvent.setup() };
}

const save = () => screen.getByRole('button', { name: 'Save' });
const settle = () => act(() => new Promise((resolve) => setTimeout(resolve)));
const focusWindow = () =>
  act(() => {
    window.dispatchEvent(new Event('focus'));
    return Promise.resolve();
  });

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

describe('a change straight from one worker to another', () => {
  it('drops everything kept for the first worker before showing the second', async () => {
    const { user, queryClient, reads, renders } = await renderApp('/operations', [
      'OPERATIONS_READ',
    ]);
    queryClient.setQueryData(['customers'], ['cached']);
    const mutations = queryClient.getMutationCache();
    await mutations.build(queryClient, { mutationFn: () => Promise.resolve() }).execute(undefined);
    await user.type(screen.getByRole('textbox', { name: 'Draft' }), 'unsent');
    reads.mockImplementation(otherWorker());

    await focusWindow();

    expect(await screen.findByText('Dispatcher')).toBeInTheDocument();
    expect(screen.queryByText('Viewer')).not.toBeInTheDocument();
    expect(screen.getByRole('textbox', { name: 'Draft' })).toHaveValue('');
    expect(queryClient.getQueryData(['customers'])).toBeUndefined();
    expect(mutations.getAll()).toEqual([]);
    expect(queryClient.getQueryData(['session'])).toMatchObject({ workerId: '8' });
    const second = renders.filter(([workerId]) => workerId === '8');
    expect(second.length).toBeGreaterThan(0);
    expect(second.every(([, cached]) => cached === undefined)).toBe(true);
  });

  it("does not tell the second worker about the first one's refused save", async () => {
    const { user, reads, saves } = await renderApp();
    reads.mockImplementation(otherWorker());

    await user.click(save());

    expect(await screen.findByText('Dispatcher')).toBeInTheDocument();
    await settle();
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();

    await user.click(save());

    expect(await screen.findByRole('alert')).toHaveTextContent('Your change was not saved');
    expect(saves).toHaveBeenCalledTimes(2);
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
    expect(reads).toHaveBeenCalledTimes(2);
  });
});

const sectionLink = () => screen.queryByRole('link', { name: 'Operations' });
const forbidden = () => screen.findByRole('heading', { level: 1, name: 'Access denied' });

describe('a re-read of the session', () => {
  it.each([
    ['a forbidden answer', (user: ReturnType<typeof userEvent.setup>) => user.click(save())],
    ['window focus', () => focusWindow()],
  ])('after %s shows changed capabilities without a reload', async (_, ask) => {
    const { user, router, reads, saves } = await renderApp('/operations', ['OPERATIONS_READ']);
    saves.mockImplementation(refusedSave('ACCESS_DENIED'));
    expect(sectionLink()).toBeInTheDocument();
    reads.mockImplementation(signedIn());

    await ask(user);

    expect(await forbidden()).toBeInTheDocument();
    expect(sectionLink()).not.toBeInTheDocument();
    expect(router.state.location.pathname).toBe('/operations');
  });

  it('on focus shows "session ended" for a session that ended elsewhere', async () => {
    const { reads } = await renderApp();
    reads.mockImplementation(signedOut());

    await focusWindow();

    expect(await screen.findByRole('alert')).toHaveTextContent('Your session ended');
  });

  it.each([
    ['another focus', () => focusWindow()],
    ['a forbidden answer', (user: ReturnType<typeof userEvent.setup>) => user.click(save())],
  ])('asked for by %s during a running read happens after it, once', async (_, ask) => {
    const { user, reads, saves } = await renderApp('/operations', ['OPERATIONS_READ']);
    saves.mockImplementation(refusedSave('ACCESS_DENIED'));
    // A read that never answers: only a read made after it can show the change.
    reads.mockImplementationOnce(() => new Promise<Response>(() => {}));
    await focusWindow();
    await waitFor(() => expect(reads).toHaveBeenCalledTimes(2));
    reads.mockImplementation(signedIn());

    await ask(user);

    expect(await forbidden()).toBeInTheDocument();
    await settle();
    expect(reads).toHaveBeenCalledTimes(3);
  });

  it('is not repeated when the read itself is forbidden', async () => {
    const { reads } = await renderApp();
    reads.mockImplementation(
      stubContractFetch('/api/v1/session', 'get', 403, refusal(403, 'ACCESS_DENIED')),
    );

    await focusWindow();
    await settle();
    await settle();

    expect(reads).toHaveBeenCalledTimes(2);
    expect(screen.getByRole('navigation', { name: 'Main' })).toBeInTheDocument();
  });
});
