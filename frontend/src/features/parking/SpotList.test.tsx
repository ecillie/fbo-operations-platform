import { QueryClientProvider } from '@tanstack/react-query';
import { act, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { HttpResponse } from 'msw';
import { type ReactNode, useState } from 'react';
import { MemoryRouter } from 'react-router';
import { describe, expect, it, onTestFinished, vi } from 'vitest';

import { createApiClient, createQueryClient, type Schemas } from '../../api';
import { findAxeViolations } from '../../shared/testing/axe';
import { contractResponse } from '../../shared/testing/contract';
import { pageResponse, parkingSpot } from '../../shared/testing/parking';
import { renderThemed } from '../../shared/testing/render';
import { offContractHandler, receivedRequests, server } from '../../shared/testing/server';
import { refusal } from '../../shared/testing/session';
import { SpotList } from './SpotList';

type ParkingSpot = Schemas['ParkingSpot'];

const SPOTS = '/api/v1/parking-spots';

function spot(code: string, changes: Partial<ParkingSpot> = {}): ParkingSpot {
  return { ...parkingSpot(code), operationalStatus: 'AVAILABLE', ...changes };
}

const occupied = { occupied: true, available: false };
const outOfService = { operationalStatus: 'OUT_OF_SERVICE', available: false } as const;

/** An API whose spots a test can change, hold back or fail between reads, two to a page. */
function fakeApi(spots: ParkingSpot[]) {
  const api = { spots, failing: false, held: Promise.resolve() };
  server.use(
    offContractHandler(SPOTS, 'get', async (request) => {
      await api.held;
      if (api.failing) {
        return contractResponse(SPOTS, 'get', 503, refusal(503, 'DATABASE_UNAVAILABLE'))();
      }
      const number = Number(new URL(request.url).searchParams.get('page'));
      return contractResponse(
        SPOTS,
        'get',
        200,
        pageResponse(api.spots.slice(number * 2, number * 2 + 2), {
          number,
          size: 2,
          totalElements: api.spots.length,
          totalPages: Math.ceil(api.spots.length / 2),
        }),
      )();
    }),
  );
  return api;
}

type Options = {
  areaCode?: string;
  initialPage?: number;
  renderOccupant?: (spot: ParkingSpot) => ReactNode;
};

function show({ areaCode, initialPage = 0, renderOccupant }: Options = {}) {
  const session = { getCsrfToken: () => undefined, onRefused: vi.fn() };
  const client = createApiClient({ session });
  const cache = createQueryClient();
  // The retry rules have their own tests; here a failure should show at once.
  cache.setDefaultOptions({ queries: { retry: false } });

  function Page() {
    const [page, setPage] = useState(initialPage);
    return (
      <SpotList
        client={client}
        areaCode={areaCode}
        page={page}
        onPageChange={setPage}
        renderOccupant={renderOccupant}
        timeZone="America/New_York"
      />
    );
  }

  const user = userEvent.setup();
  const view = renderThemed(
    <QueryClientProvider client={cache}>
      <MemoryRouter>
        <Page />
      </MemoryRouter>
    </QueryClientProvider>,
  );
  return { user, cache, ...view };
}

/** The cells of the row of one spot, after its code. */
async function cellsOf(code: string) {
  const row = (await screen.findByRole('link', { name: code })).closest('tr')!;
  return within(row)
    .getAllByRole('cell')
    .slice(1)
    .map((cell) => cell.textContent);
}

describe('SpotList', () => {
  it('says service status and occupancy of each spot as two facts', async () => {
    fakeApi([spot('A1'), spot('A2', { ...outOfService, ...occupied })]);
    const { container } = show();

    expect(await cellsOf('A1')).toEqual(['Stand A1', 'In service', 'Not occupied', 'None']);
    expect(await cellsOf('A2')).toEqual([
      'Stand A2',
      'Out of service',
      'Occupied',
      'Aircraft not known',
    ]);
    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });

  it('shows what the page hands in for the aircraft of an occupied spot', async () => {
    fakeApi([spot('A1'), spot('A2', occupied)]);
    const renderOccupant = vi.fn((of: ParkingSpot) => <a href={`/visits/${of.code}`}>N123AB</a>);
    show({ renderOccupant });

    const link = await screen.findByRole('link', { name: 'N123AB' });
    expect(link).toHaveAttribute('href', '/visits/A2');
    expect(renderOccupant).not.toHaveBeenCalledWith(expect.objectContaining({ code: 'A1' }));
  });

  it('says that the aircraft is not known when the page hands in null', async () => {
    fakeApi([spot('A1', occupied)]);
    show({ renderOccupant: () => null });

    expect(await cellsOf('A1')).toContain('Aircraft not known');
  });

  it('links each spot to its page, with the code encoded', async () => {
    // The contract allows no code that needs encoding, so this answer is not checked against it.
    server.use(
      offContractHandler(SPOTS, 'get', () =>
        HttpResponse.json(pageResponse([spot('A 1/B')], { size: 2 })),
      ),
    );
    show();

    expect(await screen.findByRole('link', { name: 'A 1/B' })).toHaveAttribute(
      'href',
      '/parking/spots/A%201%2FB',
    );
  });

  it('reads the area and turns pages without dropping the focus', async () => {
    fakeApi([spot('A1'), spot('A2'), spot('A3')]);
    const { user } = show({ areaCode: 'APRON-1' });

    await screen.findByRole('link', { name: 'A1' });
    const next = screen.getByRole('button', { name: 'Next' });
    await user.click(next);

    expect(await screen.findByRole('link', { name: 'A3' })).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'A1' })).not.toBeInTheDocument();
    expect(next).toHaveFocus();
    const queries = receivedRequests().map(({ url }) => new URL(url).search);
    expect(queries).toEqual(['?areaCode=APRON-1&page=0', '?areaCode=APRON-1&page=1']);
  });

  it('says that the next page is loading until its spots are there', async () => {
    const api = fakeApi([spot('A1'), spot('A2'), spot('A3')]);
    const { user } = show();
    await screen.findByRole('link', { name: 'A1' });
    const status = screen.getByRole('status');
    expect(status).toHaveTextContent('1 to 2 of 3');

    let release = () => {};
    api.held = new Promise<void>((resolve) => {
      release = resolve;
    });
    const next = screen.getByRole('button', { name: 'Next' });
    await user.click(next);

    expect(status).toHaveTextContent('Loading page 2');
    expect(screen.getByRole('link', { name: 'A1' })).toBeInTheDocument();
    expect(next).toHaveFocus();

    release();
    expect(await screen.findByRole('link', { name: 'A3' })).toBeInTheDocument();
    expect(status).toHaveTextContent('3 to 3 of 3');
    expect(next).toHaveFocus();
  });

  it.each([
    ['APRON-1', 0, 'This area has no parking spots.'],
    [undefined, 0, 'There are no parking spots.'],
    ['APRON-1', 2, 'This area has no parking spots.'],
  ])('says that area %s has no spots on page %i', async (areaCode, initialPage, message) => {
    fakeApi([]);
    const { container } = show({ areaCode, initialPage });

    expect(await screen.findByText(message)).toBeInTheDocument();
    expect(screen.queryByRole('table')).not.toBeInTheDocument();
    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });

  it('says that the spots could not be loaded, and reads them again on Retry', async () => {
    const api = fakeApi([spot('A1')]);
    api.failing = true;
    const { user, container } = show();

    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('The parking spots could not be loaded.');
    expect(alert).toHaveTextContent('Request ID:');
    await expect(findAxeViolations(container)).resolves.toEqual([]);

    api.failing = false;
    await user.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByRole('link', { name: 'A1' })).toBeInTheDocument();
  });

  it('keeps the rows and says they may be out of date when a later read fails', async () => {
    const api = fakeApi([spot('A1')]);
    // Only the clock is faked, so the time of the read is known and the timers still run.
    vi.useFakeTimers({ toFake: ['Date'] });
    onTestFinished(() => void vi.useRealTimers());
    vi.setSystemTime('2026-08-09T14:18:00Z');
    const { user, cache, container } = show();
    await screen.findByRole('link', { name: 'A1' });

    api.failing = true;
    await act(() => cache.refetchQueries());

    expect(
      await screen.findByText('This data may be out of date. Last updated 10:18 EDT / 14:18Z.'),
    ).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'A1' })).toBeInTheDocument();
    await expect(findAxeViolations(container)).resolves.toEqual([]);

    api.failing = false;
    await user.click(screen.getByRole('button', { name: 'Refresh' }));
    await vi.waitFor(() =>
      expect(screen.queryByText(/may be out of date/)).not.toBeInTheDocument(),
    );
  });
});
