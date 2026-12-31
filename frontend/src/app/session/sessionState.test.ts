import { describe, expect, it } from 'vitest';

import { ApiFailure } from '../../api';
import { sessionData } from '../../shared/testing/session';
import { type SessionFacts, toSessionState } from './sessionState';

const session = sessionData satisfies SessionFacts['data'];

const facts = (overrides: Partial<SessionFacts>): SessionFacts => ({
  data: undefined,
  error: null,
  lost: false,
  signOutPhase: 'none',
  ...overrides,
});

describe('toSessionState', () => {
  it('is loading before the first answer', () => {
    expect(toSessionState(facts({}))).toEqual({ status: 'loading' });
  });

  it('gives the signed-in worker without the CSRF token', () => {
    expect(toSessionState(facts({ data: session }))).toStrictEqual({
      status: 'signed-in',
      workerId: '7',
      role: 'VIEWER',
      capabilities: [],
      airportTimezone: 'UTC',
    });
  });

  it.each([
    ['America/New_York', 'America/New_York'],
    [undefined, 'UTC'],
    ['', 'UTC'],
    ['Mars/Olympus_Mons', 'UTC'],
    ['+05:00', 'UTC'],
    ['-05:00', 'UTC'],
  ])('hands over the airport zone %s as %s', (sent, handed) => {
    const data = { ...session, airportTimezone: sent };
    expect(toSessionState(facts({ data }))).toMatchObject({ airportTimezone: handed });
  });

  it('stays signed in when a later read fails', () => {
    const error = new Error('offline');
    expect(toSessionState(facts({ data: session, error }))).toMatchObject({ status: 'signed-in' });
  });

  it.each([
    [false, undefined],
    [true, 'ended'],
  ])('says whether the session was lost: %s', (lost, reason) => {
    expect(toSessionState(facts({ data: null, lost }))).toEqual({
      status: 'signed-out',
      reason,
    });
  });

  it.each(['pending', 'done'] as const)('is signed out by choice when sign-out is %s', (phase) => {
    expect(toSessionState(facts({ data: null, lost: true, signOutPhase: phase }))).toEqual({
      status: 'signed-out',
      reason: 'by-choice',
    });
  });

  it('is unavailable with the request id of a failed first read', () => {
    const error = new ApiFailure({ kind: 'server-error', message: 'Down', requestId: 'request-1' });
    expect(toSessionState(facts({ error }))).toEqual({
      status: 'unavailable',
      requestId: 'request-1',
    });
  });

  it('is unavailable without a request id for any other error', () => {
    expect(toSessionState(facts({ error: new Error('boom') }))).toEqual({
      status: 'unavailable',
      requestId: undefined,
    });
  });
});
