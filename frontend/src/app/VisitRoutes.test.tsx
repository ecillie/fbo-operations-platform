import { QueryClientProvider, QueryObserver } from '@tanstack/react-query';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { HttpResponse } from 'msw';
import { createMemoryRouter } from 'react-router';
import { RouterProvider } from 'react-router/dom';
import { describe, expect, it, onTestFinished, vi } from 'vitest';

import { createApiClient, createQueryClient } from '../api';
import { parkingKeys } from '../features/parking';
import { AppTheme } from '../shared';
import { findAxeViolations } from '../shared/testing/axe';
import { contractResponse } from '../shared/testing/contract';
import { pageResponse, parkingSpot, rankedParkingSpot } from '../shared/testing/parking';
import { offContractHandler, receivedRequests, server } from '../shared/testing/server';
import { csrfToken } from '../shared/testing/session';
import { type ExampleVisit, onRampVisit, visitDetailResponse } from '../shared/testing/visits';
import { SessionContext, type SessionContextValue } from './session/session';
import { SessionCapabilities } from './shell/SessionCapabilities';
import { VisitRoutes } from './VisitRoutes';

const VISIT = '/api/v1/aircraft-visits/{visitId}';
const SPOTS = '/api/v1/parking-spots';
const meta = { requestId: '0198a6c1-2f31-7b0e-8a44-0242ac120002' };

const inbound: ExampleVisit = {
  ...onRampVisit,
  status: 'INBOUND',
  parkingSpotCode: null,
  actualArrivalAt: null,
};
const parked: ExampleVisit = { ...onRampVisit, parkingSpotCode: 'A1' };

/**
 * A server with the visit and the spots A1, B2 and C3, of which A1 and B2 are preferred. The spot
 * the visit holds is occupied, and a step changes the visit.
 */
function fakeServer(first: ExampleVisit) {
  let visit = first;
  server.use(
    offContractHandler(VISIT, 'get', () => HttpResponse.json(visitDetailResponse(visit))),
    offContractHandler(SPOTS, 'get', (request) => {
      const ranked = new URL(request.url).searchParams.has('preferredForCategory');
      const spots = ['A1', 'B2', 'C3'].map((code) => {
        const occupied = visit.parkingSpotCode === code;
        const spot = ranked
          ? rankedParkingSpot(code, { rank: 1, source: 'SPOT', sourceCode: code })
          : parkingSpot(code);
        return { ...spot, occupied, available: !occupied };
      });
      const items = ranked ? spots.filter(({ code }) => code !== 'C3') : spots;
      return contractResponse(SPOTS, 'get', 200, pageResponse(items))();
    }),
  );
  for (const step of ['arrival', 'parking', 'departure'] as const) {
    server.use(
      offContractHandler(`${VISIT}/${step}`, 'post', async (request) => {
        const body = (await request.json()) as { parkingSpotCode?: string };
        visit =
          step === 'departure'
            ? { ...visit, status: 'DEPARTED', parkingSpotCode: null }
            : { ...visit, status: 'ON_RAMP', parkingSpotCode: body.parkingSpotCode! };
        return HttpResponse.json({ data: visit, meta });
      }),
    );
  }
}

function show() {
  const cache = createQueryClient();
  const element = (
    <SessionCapabilities>
      <VisitRoutes />
    </SessionCapabilities>
  );
  const router = createMemoryRouter([{ path: '/visits/*', element }], {
    initialEntries: ['/visits/1842'],
  });
  // StubSession's client has no CSRF token, so it cannot send a step.
  const session: SessionContextValue = {
    session: {
      status: 'signed-in',
      workerId: '1',
      role: 'VIEWER',
      capabilities: ['VISITS_READ', 'VISITS_WRITE'],
      airportTimezone: 'America/New_York',
    },
    api: createApiClient({ session: { getCsrfToken: () => csrfToken, onRefused: vi.fn() } }),
    refresh: () => Promise.resolve(),
    signOut: () => Promise.resolve(),
  };
  render(
    <SessionContext.Provider value={session}>
      <QueryClientProvider client={cache}>
        <AppTheme>
          <main>
            <RouterProvider router={router} />
          </main>
        </AppTheme>
      </QueryClientProvider>
    </SessionContext.Provider>,
  );
  // A read of the Parking section that the forms do not make themselves.
  const readAreas = vi.fn(() => Promise.resolve([]));
  onTestFinished(
    new QueryObserver(cache, { queryKey: parkingKeys.areaTree(), queryFn: readAreas }).subscribe(
      () => {},
    ),
  );
  return { user: userEvent.setup(), readAreas };
}

type User = ReturnType<typeof userEvent.setup>;

const button = (name: string) => screen.findByRole('button', { name });
const picker = () => screen.findByRole('combobox', { name: /Parking spot/ });
const option = (code: string) => screen.getByRole('option', { name: new RegExp(`^${code},`) });
const options = () => screen.getAllByRole('option').map((item) => item.textContent);
const reason = () => screen.queryByRole('textbox', { name: /Reason for passing over/ });
const closed = () => waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

async function choose(user: User, code: string) {
  await user.click(await picker());
  await user.click(option(code));
}

const rankedCategories = () =>
  receivedRequests()
    .map(({ url }) => new URL(url).searchParams.get('preferredForCategory'))
    .filter(Boolean);

describe('VisitRoutes', () => {
  it('parks an arriving aircraft with the ranked picker, and reads the parking again', async () => {
    fakeServer(inbound);
    const { user, readAreas } = show();

    await user.click(await button('Record arrival'));
    await user.click(await picker());
    expect(options()).toEqual([
      'A1, Stand A1 · Preferred',
      'B2, Stand B2 · Preferred',
      'C3, Stand C3',
    ]);
    expect(rankedCategories()).toEqual(['PISTON']);

    await user.click(option('C3'));
    expect(reason()).toBeInTheDocument();
    await expect(findAxeViolations(screen.getByRole('dialog'))).resolves.toEqual([]);
    await choose(user, 'B2');
    expect(reason()).not.toBeInTheDocument();

    expect(readAreas).toHaveBeenCalledTimes(1);
    await user.click(await button('Park aircraft'));
    await closed();

    await waitFor(() => expect(readAreas).toHaveBeenCalledTimes(2));
  });

  it('moves an aircraft, and shows the new occupancy in the next picker', async () => {
    fakeServer(parked);
    const { user, readAreas } = show();

    await user.click(await button('Change spot'));
    await choose(user, 'B2');
    expect(rankedCategories()).toEqual(['PISTON']);

    await user.click(await button('Move aircraft'));
    await closed();
    await waitFor(() => expect(readAreas).toHaveBeenCalledTimes(2));

    await user.click(await button('Change spot'));
    await user.click(await picker());
    await waitFor(() =>
      expect(options()).toEqual([
        'A1, Stand A1 · Preferred',
        'B2, Stand B2 · Present spot · Preferred',
        'C3, Stand C3',
      ]),
    );
  });

  it('reads the parking again after a departure', async () => {
    fakeServer(parked);
    const { user, readAreas } = show();

    await user.click(await button('Record departure'));
    expect(readAreas).toHaveBeenCalledTimes(1);
    await user.click(await button('Record departure'));
    await closed();

    await waitFor(() => expect(readAreas).toHaveBeenCalledTimes(2));
  });
});
