import { QueryClientProvider } from '@tanstack/react-query';
import { act, renderHook, waitFor } from '@testing-library/react';
import { HttpResponse } from 'msw';
import type { ReactNode } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { createApiClient, createQueryClient, type Schemas } from '../../api';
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

function refusal(code: string, headers?: Record<string, string>) {
  return HttpResponse.json(
    { error: { code, message: 'Not done.', ...meta, retryable: false } },
    { status: 409, headers },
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
      expect(result.current.state).toEqual({ status: 'unknown', retrying: false }),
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
      }),
    );
    act(() => result.current.retry());
    expect(sentKeys()).toHaveLength(2);

    await act(() => vi.advanceTimersByTimeAsync(30_000));
    expect(result.current.state).toEqual({ status: 'unknown', retrying: false });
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
