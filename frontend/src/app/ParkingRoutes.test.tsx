import { screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { findAxeViolations } from '../shared/testing/axe';
import {
  areaTreeResponse,
  jetCategory,
  pageResponse,
  parkingSpot,
  spotPreferencesResponse,
  spotResponse,
} from '../shared/testing/parking';
import {
  contractHandler,
  networkFailureHandler,
  offContractHandler,
  receivedRequests,
  server,
} from '../shared/testing/server';
import { requestId, sessionData } from '../shared/testing/session';
import { onRampVisit, visitListResponse } from '../shared/testing/visits';
import { renderServedRoutes } from './testing/renderApp';

const VISITS = '/api/v1/aircraft-visits';

const occupiedSpot = (code: string) => ({
  ...parkingSpot(code),
  occupied: true,
  available: false,
});

// A1 has a visit, B2 is occupied without one, and the visit that names C3 does not make it occupied.
const spots = [occupiedSpot('A1'), occupiedSpot('B2'), parkingSpot('C3')];
const visits = [
  onRampVisit,
  { ...onRampVisit, visitId: '1843', tailNumber: 'N9', parkingSpotCode: 'C3' },
];

const serveParking = (capabilities: string[]) =>
  server.use(
    contractHandler('/api/v1/session', 'get', 200, {
      data: { ...sessionData, capabilities },
      meta: { requestId, timestamp: '2026-08-09T14:18:02.511Z' },
    }),
    contractHandler('/api/v1/parking-areas', 'get', 200, areaTreeResponse),
    contractHandler('/api/v1/parking-spots', 'get', 200, pageResponse(spots)),
    contractHandler('/api/v1/parking-spots/{spotCode}', 'get', 200, {
      ...spotResponse,
      data: occupiedSpot('A1'),
    }),
    contractHandler(
      '/api/v1/parking-spots/{spotCode}/preferences',
      'get',
      200,
      spotPreferencesResponse,
    ),
    contractHandler('/api/v1/aircraft-categories', 'get', 200, pageResponse([jetCategory])),
  );

const serveVisits = () =>
  server.use(contractHandler(VISITS, 'get', 200, visitListResponse(visits)));

const visitRequests = () =>
  receivedRequests().filter(({ url }) => new URL(url).pathname === VISITS);

/** The text of the last cell of a spot's row, which is the aircraft. */
const aircraftOn = (code: string) =>
  screen.getByRole('link', { name: code }).closest('tr')!.lastElementChild;

/** The aircraft as the page of one spot says it. */
const aircraftOnPage = () => screen.getByText('Aircraft', { selector: 'dt' }).nextElementSibling;

afterEach(() => {
  // The window width stub.
  vi.unstubAllGlobals();
});

describe('the aircraft on parking spots', () => {
  it('names the aircraft on an occupied spot, linked to its visit', async () => {
    serveParking(['PARKING_READ', 'VISITS_READ']);
    serveVisits();
    const { container } = renderServedRoutes('/parking');

    expect(await screen.findByRole('link', { name: 'N172SP' })).toHaveAttribute(
      'href',
      '/visits/1842',
    );
    expect(aircraftOn('A1')).toHaveTextContent('N172SP');
    expect(aircraftOn('B2')).toHaveTextContent('Aircraft not known');
    expect(aircraftOn('C3')).toHaveTextContent('None');
    expect(screen.queryByRole('link', { name: 'N9' })).not.toBeInTheDocument();
    expect(visitRequests()).toHaveLength(1);
    expect(new URL(visitRequests()[0].url).searchParams.getAll('status')).toEqual(['ON_RAMP']);
    expect(await findAxeViolations(container)).toEqual([]);
  });

  it('names the aircraft on the page of a spot', async () => {
    serveParking(['PARKING_READ', 'VISITS_READ']);
    serveVisits();
    renderServedRoutes('/parking/spots/A1');

    expect(await screen.findByRole('link', { name: 'N172SP' })).toHaveAttribute(
      'href',
      '/visits/1842',
    );
    expect(aircraftOnPage()).toHaveTextContent('N172SP');
  });

  it('sends no visit request for a worker who may not read visits', async () => {
    serveParking(['PARKING_READ']);
    const { router } = renderServedRoutes('/parking');

    expect(await screen.findByRole('link', { name: 'A1' })).toBeInTheDocument();
    expect(aircraftOn('A1')).toHaveTextContent('Aircraft not known');
    expect(aircraftOn('C3')).toHaveTextContent('None');

    await router.navigate('/parking/spots/A1');

    await screen.findByRole('heading', { level: 1, name: 'Stand A1' });
    expect(aircraftOnPage()).toHaveTextContent('Aircraft not known');
    expect(visitRequests()).toHaveLength(0);
  });

  it('shows the spots while the visits are still being read', async () => {
    serveParking(['PARKING_READ', 'VISITS_READ']);
    server.use(offContractHandler(VISITS, 'get', () => new Promise<Response>(() => {})));
    renderServedRoutes('/parking');

    expect(await screen.findByRole('link', { name: 'A1' })).toBeInTheDocument();
    expect(aircraftOn('A1')).toHaveTextContent('Aircraft not known');
  });

  it('stops naming an aircraft when the visits can no longer be read', async () => {
    serveParking(['PARKING_READ', 'VISITS_READ']);
    serveVisits();
    const { pagesCache } = renderServedRoutes('/parking');
    await screen.findByRole('link', { name: 'N172SP' });

    server.use(networkFailureHandler(VISITS, 'get'));
    await pagesCache().invalidateQueries({ queryKey: ['visits'] });

    await waitFor(() => expect(aircraftOn('A1')).toHaveTextContent('Aircraft not known'));
    expect(screen.queryByRole('link', { name: 'N172SP' })).not.toBeInTheDocument();
  });
});
