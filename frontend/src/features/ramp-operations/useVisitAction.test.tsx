import { QueryClientProvider } from '@tanstack/react-query';
import { act, render, renderHook, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { HttpResponse } from 'msw';
import type { ReactNode } from 'react';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { type ApiFailure, createApiClient, createQueryClient, type Schemas } from '../../api';
import { LeaveWarning } from '../../shared';
import { offContractHandler, receivedRequests, server } from '../../shared/testing/server';
import { onRampVisit } from '../../shared/testing/visits';
import { createVisitMutation, recordVisitDepartureMutation } from './mutations';
import { useVisitAction } from './useVisitAction';

const meta = { requestId: '0198a6c1-2f31-7b0e-8a44-0242ac120002' };
const { visitId } = onRampVisit;
const departure = { visitId, body: { actualDepartureAt: '2026-08-10T15:52:00Z' } };
const departed: Schemas['AircraftVisit'] = {
  ...onRampVisit,
  status: 'DEPARTED',
  actualDepartureAt: departure.body.actualDepartureAt,
};

const lost = () => HttpResponse.error();
const confirmed = () => HttpResponse.json({ data: departed, meta });

function refusal(code: string, headers?: Record<string, string>, status = 409) {
  return HttpResponse.json(
    { error: { code, message: 'Not done.', ...meta, retryable: false } },
    { status, headers },
  );
}

/** Answers the departures in turn; the last answer also serves every later one. */
function serve(...answers: (() => Response | Promise<Response>)[]) {
  server.use(
    offContractHandler('/api/v1/aircraft-visits/{visitId}/departure', 'post', () =>
      (answers.length > 1 ? answers.shift()! : answers[0])(),
    ),
  );
}

function sentKeys() {
  return receivedRequests().map(({ headers }) => headers.get('Idempotency-Key'));
}

const session = { getCsrfToken: () => 'a'.repeat(64), onRefused: vi.fn() };

function setUp(visit: Schemas['AircraftVisit'] = onRampVisit) {
  const client = createApiClient({ session });
  const cache = createQueryClient();
  const options = recordVisitDepartureMutation(client, cache);
  const { result, rerender } = renderHook(
    (read: Schemas['AircraftVisit']) =>
      useVisitAction(options, read, ({ status }) => status === 'DEPARTED'),
    {
      initialProps: visit,
      wrapper: ({ children }: { children: ReactNode }) => (
        <QueryClientProvider client={cache}>{children}</QueryClientProvider>
      ),
    },
  );
  const reaches = (status: string) =>
    waitFor(() => expect(result.current.state.status).toBe(status));
  async function send() {
    act(() => result.current.send(departure));
    await waitFor(() => expect(result.current.state.status).not.toBe('sending'));
  }
  return { result, rerender, reaches, send };
}

/** A small page that warns from the hook's state, as the pages with these actions do. */
function renderPage() {
  const cache = createQueryClient();
  const options = recordVisitDepartureMutation(createApiClient({ session }), cache);
  function Page() {
    const { state, send, retry, discard } = useVisitAction(options, onRampVisit, () => false);
    return (
      <main>
        <p role="status">
          {state.status === 'unknown' && state.retrying ? 'retrying' : state.status}
        </p>
        <button onClick={() => send(departure)}>Send</button>
        <button onClick={retry}>Retry</button>
        <button onClick={discard}>Discard</button>
        <LeaveWarning when={state.status === 'unknown'} message="No result yet." />
      </main>
    );
  }
  const router = createMemoryRouter([
    { path: '/', element: <Page /> },
    { path: '/other', element: <h1>Other</h1> },
  ]);
  render(
    <QueryClientProvider client={cache}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  );
  return { user: userEvent.setup(), router };
}

// A browser shows its own warning when the event's default action is prevented.
function unloadIsHeld() {
  return !window.dispatchEvent(new Event('beforeunload', { cancelable: true }));
}

afterEach(() => {
  vi.useRealTimers();
});

describe('useVisitAction', () => {
  it('retries a lost answer with the same request and key, and keys a new action anew', async () => {
    serve(lost, confirmed);
    const { result, reaches, send } = setUp();

    expect(result.current.state).toEqual({ status: 'idle' });
    await send();
    expect(result.current.state).toEqual({ status: 'unknown', retrying: false });

    act(() => result.current.retry());
    await reaches('confirmed');
    expect(result.current.state).toEqual({ status: 'confirmed', visit: departed });

    await send();

    const [first, retried, next] = sentKeys();
    expect(retried).toBe(first);
    expect(next).not.toBe(first);
    const [firstRequest, retriedRequest] = receivedRequests();
    expect(retriedRequest.body).toBe(firstRequest.body);
  });

  it('sends nothing new while a request is in flight or unknown', async () => {
    serve(lost);
    const { result, reaches } = setUp();

    act(() => {
      result.current.send(departure);
      result.current.send(departure);
    });
    await reaches('unknown');
    act(() => result.current.send(departure));
    act(() => {
      result.current.retry();
      result.current.retry();
      result.current.discard();
    });
    // The result is still unknown while the request is sent again.
    expect(result.current.state).toEqual({ status: 'unknown', retrying: true });
    await waitFor(() =>
      expect(result.current.state).toMatchObject({ status: 'unknown', retrying: false }),
    );

    expect(sentKeys()).toHaveLength(2);
  });

  it('stays unknown while the first request is in progress, and waits to retry', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    serve(lost, () => refusal('IDEMPOTENCY_IN_PROGRESS', { 'Retry-After': '30' }), confirmed);
    const { result, reaches, send } = setUp();
    await send();

    act(() => result.current.retry());
    await waitFor(() =>
      expect(result.current.state).toEqual({
        status: 'unknown',
        retrying: false,
        retryAt: expect.any(Number) as number,
        failure: expect.objectContaining({ code: 'IDEMPOTENCY_IN_PROGRESS' }) as ApiFailure,
      }),
    );
    act(() => result.current.retry());
    expect(sentKeys()).toHaveLength(2);

    await act(() => vi.advanceTimersByTimeAsync(30_000));
    expect(result.current.state).toMatchObject({ status: 'unknown', retryAt: undefined });
    act(() => result.current.retry());
    await reaches('confirmed');

    expect(new Set(sentKeys()).size).toBe(1);
  });

  it('can retry at once when the server names no time', async () => {
    serve(() => refusal('IDEMPOTENCY_IN_PROGRESS'), confirmed);
    const { result, reaches, send } = setUp();
    await send();

    expect(result.current.state).toEqual({ status: 'unknown', retrying: false });
    act(() => result.current.retry());
    await reaches('confirmed');
  });

  it('ends the action on any other refusal', async () => {
    serve(() => refusal('VISIT_STATUS_CONFLICT'), confirmed);
    const { result, send } = setUp();
    await send();

    expect(result.current.state).toMatchObject({
      status: 'refused',
      failure: { code: 'VISIT_STATUS_CONFLICT' },
    });
    act(() => result.current.retry());
    expect(sentKeys()).toHaveLength(1);

    await send();
    const [first, next] = sentKeys();
    expect(next).not.toBe(first);
  });

  it.each([
    ['an ended session', 401, 'UNAUTHENTICATED', 'unauthenticated', undefined],
    ['a missing permission', 403, 'ACCESS_DENIED', 'forbidden', undefined],
    ['an overloaded server', 429, 'RATE_LIMITED', 'rate-limited', 30],
    ['a key stored for another worker', 409, 'IDEMPOTENCY_KEY_REUSED', 'conflict', undefined],
  ])('stays unknown when a retry meets %s', async (_, status, code, kind, wait) => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const headers: Record<string, string> = wait ? { 'Retry-After': String(wait) } : {};
    serve(lost, () => refusal(code, headers, status), confirmed);
    const { result, reaches, send } = setUp();
    await send();

    act(() => result.current.retry());
    await waitFor(() =>
      expect(result.current.state).toMatchObject({
        status: 'unknown',
        retrying: false,
        failure: { kind, code },
      }),
    );
    expect(result.current.state).toHaveProperty(
      'retryAt',
      wait ? (expect.any(Number) as number) : undefined,
    );
    await act(() => vi.advanceTimersByTimeAsync((wait ?? 0) * 1_000));

    act(() => result.current.retry());
    await reaches('confirmed');
    expect(sentKeys()).toHaveLength(3);
    expect(new Set(sentKeys()).size).toBe(1);
  });

  it.each([
    [400, 'VALIDATION_FAILED'],
    [404, 'VISIT_NOT_FOUND'],
    [409, 'VISIT_STATUS_CONFLICT'],
    [422, 'VISIT_TIME_INVALID'],
  ])('ends the action when a retry is judged with %i', async (status, code) => {
    serve(lost, () => refusal(code, {}, status));
    const { result, reaches, send } = setUp();
    await send();

    act(() => result.current.retry());
    await reaches('refused');
    act(() => result.current.retry());

    expect(sentKeys()).toHaveLength(2);
  });

  it('takes a reused key on a first attempt as a refusal', async () => {
    serve(() => refusal('IDEMPOTENCY_KEY_REUSED'));
    const { result, send } = setUp();
    await send();

    expect(result.current.state.status).toBe('refused');
  });

  it.each(['confirmed', 'refused', 'discarded'])(
    'holds the page while the result is unknown, and frees it once %s',
    async (ending) => {
      let answer: (response: Response) => void = () => {};
      serve(lost, () => new Promise<Response>((resolve) => (answer = resolve)));
      const { user, router } = renderPage();
      const press = (name: string) => user.click(screen.getByRole('button', { name }));
      const shows = (status: string) =>
        waitFor(() => expect(screen.getByRole('status')).toHaveTextContent(status));
      async function expectHeld() {
        expect(unloadIsHeld()).toBe(true);
        await act(() => router.navigate('/other'));
        expect(router.state.location.pathname).toBe('/');
        await press('Stay');
        await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
      }

      await press('Send');
      await shows('unknown');
      await expectHeld();
      await press('Retry');
      await shows('retrying');
      await expectHeld();
      await waitFor(() => expect(sentKeys()).toHaveLength(2));
      act(() =>
        answer(
          ending === 'confirmed'
            ? confirmed()
            : ending === 'refused'
              ? refusal('VISIT_STATUS_CONFLICT')
              : lost(),
        ),
      );
      if (ending === 'discarded') {
        await shows('unknown');
        await expectHeld();
        await press('Discard');
      }
      await shows(ending === 'discarded' ? 'idle' : ending);

      expect(unloadIsHeld()).toBe(false);
      await act(() => router.navigate('/other'));
      expect(router.state.location.pathname).toBe('/other');
    },
  );

  it('says so when a discarded request takes effect late', async () => {
    serve(lost);
    const { result, rerender, send } = setUp();
    await send();

    act(() => result.current.discard());
    expect(result.current.state).toEqual({ status: 'idle' });
    act(() => result.current.retry());
    expect(sentKeys()).toHaveLength(1);

    rerender({ ...onRampVisit, updatedAt: '2026-08-10T15:53:00Z' });
    expect(result.current.tookEffectLate).toBe(false);

    rerender(departed);
    expect(result.current.tookEffectLate).toBe(true);

    act(() => result.current.dismissTookEffectLate());
    expect(result.current.tookEffectLate).toBe(false);
  });

  it('says nothing when the visit already showed the change at the discard', async () => {
    serve(lost);
    const { result, rerender, send } = setUp(departed);
    await send();

    act(() => result.current.discard());
    rerender({ ...departed, updatedAt: '2026-08-10T15:53:00Z' });

    expect(result.current.tookEffectLate).toBe(false);
  });

  it('says nothing about a discarded new visit, which has no read to compare', async () => {
    server.use(offContractHandler('/api/v1/aircraft-visits', 'post', lost));
    const cache = createQueryClient();
    const options = createVisitMutation(createApiClient({ session }), cache);
    const { result } = renderHook(() => useVisitAction(options, undefined, () => true), {
      wrapper: ({ children }) => (
        <QueryClientProvider client={cache}>{children}</QueryClientProvider>
      ),
    });
    act(() =>
      result.current.send({
        tailNumber: 'N172SP',
        estimatedArrivalAt: '2026-08-09T14:15:00Z',
        estimatedDepartureAt: '2026-08-10T16:00:00Z',
        notes: null,
      }),
    );
    await waitFor(() => expect(result.current.state.status).toBe('unknown'));

    act(() => result.current.discard());

    expect(result.current.state).toEqual({ status: 'idle' });
    expect(result.current.tookEffectLate).toBe(false);
  });
});
