import { useMutation, useQueryClient } from '@tanstack/react-query';
import { act, screen, waitFor } from '@testing-library/react';
import type userEvent from '@testing-library/user-event';
import { useState } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { ApiFailure } from '../../api';
import { findAxeViolations } from '../../shared/testing/axe';
import { stubContractFetch } from '../../shared/testing/contract';
import { refusal, signedInRead, signedOutRead as signedOut } from '../../shared/testing/session';
import { renderRoutes, splitFetch } from '../testing/renderApp';
import { useSession } from './session';

const otherWorker = () =>
  signedInRead({ workerId: '8', role: 'DISPATCHER', csrfToken: 'b'.repeat(64) });

const refusedSave = (code: string) =>
  stubContractFetch('/api/v1/airport-settings', 'put', 403, refusal(403, code));

// Stands in for a page that saves: the placeholder pages send nothing yet.
function Save({ failures }: { failures: unknown[] }) {
  const { api } = useSession();
  const body = {
    icaoCode: 'KTEB',
    name: 'Teterboro',
    iataCode: null,
    timezone: 'America/New_York',
    reason: 'Test save',
  };
  const send = () =>
    void api
      .PUT('/api/v1/airport-settings', { body })
      .catch((error: unknown) => failures.push(error));
  return <button onClick={send}>Save</button>;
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

// Stands in for a feature's save, which writes the server's answer into the cache it was given.
function CachedSave({ answer }: { answer: Promise<string[]> }) {
  const queryClient = useQueryClient();
  const { mutate } = useMutation({
    mutationFn: () => answer,
    onSuccess: (saved) => queryClient.setQueryData(['customers'], saved),
  });
  return <button onClick={() => mutate()}>Save to cache</button>;
}

/** The app with a save that answers only when `finish` is called. */
async function renderPendingSave() {
  let finish = () => {};
  const answer = new Promise<string[]>((resolve) => {
    finish = () => resolve(['saved by worker 7']);
  });
  const reads = signedInRead();
  const view = renderRoutes(reads, '/operations', { beside: <CachedSave answer={answer} /> });
  await screen.findByRole('navigation', { name: 'Main' });
  await view.user.click(screen.getByRole('button', { name: 'Save to cache' }));
  const finishSave = async () => {
    finish();
    await settle();
  };
  return { ...view, reads, finishSave };
}

/** The app with a save button, answering session reads and saves from two separate stubs. */
async function renderApp(path = '/operations', capabilities: string[] = []) {
  const reads = signedInRead({ capabilities });
  const saves = refusedSave('CSRF_TOKEN_INVALID');
  const renders: [string, unknown][] = [];
  const failures: unknown[] = [];
  const view = renderRoutes(splitFetch(reads, saves), path, {
    beside: (
      <>
        <Save failures={failures} />
        <Page renders={renders} />
      </>
    ),
  });
  await screen.findByRole('navigation', { name: 'Main' });
  return { ...view, reads, saves, renders, failures };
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
    const { user, router, queryClient, pagesCache, reads, saves, baseElement } =
      await renderApp('/customers?tab=open');
    const cache = pagesCache();
    cache.setQueryData(['customers'], ['cached']);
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
    await waitFor(() => expect(cache.getQueryData(['customers'])).toBeUndefined());
    expect(cache.getMutationCache().getAll()).toEqual([]);
    expect(pagesCache().getQueryData(['customers'])).toBeUndefined();
    expect(queryClient.getQueryData(['session'])).toBeNull();
    await expect(findAxeViolations(baseElement)).resolves.toEqual([]);
  });

  it('keeps the app and its cached data when the re-read finds the session', async () => {
    const { user, pagesCache, reads, saves } = await renderApp();
    const cache = pagesCache();
    cache.setQueryData(['customers'], ['cached']);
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
    expect(pagesCache()).toBe(cache);
    expect(cache.getQueryData(['customers'])).toEqual(['cached']);
  });

  it('keeps the same cache when a later read fails', async () => {
    const { pagesCache, reads } = await renderApp();
    const cache = pagesCache();
    cache.setQueryData(['customers'], ['cached']);
    reads.mockImplementation(() => Promise.reject(new TypeError('offline')));

    await focusWindow();
    await waitFor(() => expect(reads).toHaveBeenCalledTimes(4));
    await settle();

    expect(pagesCache()).toBe(cache);
    expect(cache.getQueryData(['customers'])).toEqual(['cached']);
  });

  it('keeps nothing of a save that finishes afterwards', async () => {
    const { pagesCache, reads, finishSave } = await renderPendingSave();
    reads.mockImplementation(signedOut());
    await focusWindow();
    await screen.findByRole('heading', { level: 1, name: 'Sign-in required' });

    await finishSave();

    expect(pagesCache().getQueryData(['customers'])).toBeUndefined();
    expect(pagesCache().getMutationCache().getAll()).toEqual([]);

    reads.mockImplementation(otherWorker());
    await focusWindow();

    expect(await screen.findByText('Dispatcher')).toBeInTheDocument();
    expect(pagesCache().getQueryData(['customers'])).toBeUndefined();
  });
});

describe('a change straight from one worker to another', () => {
  it('drops everything kept for the first worker before showing the second', async () => {
    const { user, queryClient, pagesCache, reads, renders } = await renderApp('/operations', [
      'OPERATIONS_READ',
    ]);
    const cache = pagesCache();
    cache.setQueryData(['customers'], ['cached']);
    const mutations = cache.getMutationCache();
    await mutations.build(cache, { mutationFn: () => Promise.resolve() }).execute(undefined);
    await user.type(screen.getByRole('textbox', { name: 'Draft' }), 'unsent');
    reads.mockImplementation(otherWorker());

    await focusWindow();

    expect(await screen.findByText('Dispatcher')).toBeInTheDocument();
    expect(screen.queryByText('Viewer')).not.toBeInTheDocument();
    expect(screen.getByRole('textbox', { name: 'Draft' })).toHaveValue('');
    expect(cache.getQueryData(['customers'])).toBeUndefined();
    expect(mutations.getAll()).toEqual([]);
    expect(pagesCache().getQueryData(['customers'])).toBeUndefined();
    expect(queryClient.getQueryData(['session'])).toMatchObject({ workerId: '8' });
    const second = renders.filter(([workerId]) => workerId === '8');
    expect(second.length).toBeGreaterThan(0);
    expect(second.every(([, cached]) => cached === undefined)).toBe(true);
  });

  it('shows the second worker nothing of a save the first one left running', async () => {
    const { pagesCache, reads, finishSave } = await renderPendingSave();
    reads.mockImplementation(otherWorker());
    await focusWindow();
    expect(await screen.findByText('Dispatcher')).toBeInTheDocument();

    await finishSave();

    expect(pagesCache().getQueryData(['customers'])).toBeUndefined();
    expect(pagesCache().getMutationCache().getAll()).toEqual([]);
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
    reads.mockImplementation(signedInRead({ csrfToken: fresh }));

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

  it('reads the session again and shows no warning for another refusal', async () => {
    const { user, reads, saves } = await renderApp();
    saves.mockImplementation(refusedSave('ACCESS_DENIED'));

    await user.click(save());
    await waitFor(() => expect(saves).toHaveBeenCalledTimes(1));
    await settle();

    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    expect(reads).toHaveBeenCalledTimes(2);
  });

  it('reads the session again and shows no warning for a 403 that is not JSON', async () => {
    const { user, reads, saves, failures } = await renderApp();
    // The contract stub only builds JSON answers, so this one is written by hand.
    saves.mockImplementation(() =>
      Promise.resolve(
        new Response('<html>Forbidden</html>', {
          status: 403,
          headers: { 'Content-Type': 'text/html' },
        }),
      ),
    );

    await user.click(save());
    await waitFor(() => expect(failures).toHaveLength(1));
    await settle();

    expect(failures[0]).toBeInstanceOf(ApiFailure);
    expect(failures[0]).toMatchObject({ kind: 'forbidden', status: 403, code: undefined });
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
    reads.mockImplementation(signedInRead());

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
    reads.mockImplementation(signedInRead());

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
