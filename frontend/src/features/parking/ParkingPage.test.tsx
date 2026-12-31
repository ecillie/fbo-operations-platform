import { QueryClientProvider } from '@tanstack/react-query';
import { act, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { describe, expect, it, vi } from 'vitest';

import { createApiClient, createQueryClient, type Schemas } from '../../api';
import { AppTheme } from '../../shared';
import { findAxeViolations } from '../../shared/testing/axe';
import { contractResponse } from '../../shared/testing/contract';
import { areaTreeResponse, pageResponse, parkingSpot } from '../../shared/testing/parking';
import { offContractHandler, receivedRequests, server } from '../../shared/testing/server';
import { refusal } from '../../shared/testing/session';
import { ParkingPage } from './ParkingPage';

const AREAS = '/api/v1/parking-areas';
const SPOTS = '/api/v1/parking-spots';

/** An API with the given areas and three spots, two to a page. */
function fakeApi(areas: Schemas['ParkingArea'][] = areaTreeResponse.data) {
  const api = { failing: false };
  const spots = ['A1', 'A2', 'A3'].map(parkingSpot);
  server.use(
    offContractHandler(AREAS, 'get', () =>
      api.failing
        ? contractResponse(AREAS, 'get', 503, refusal(503, 'DATABASE_UNAVAILABLE'))()
        : contractResponse(AREAS, 'get', 200, { ...areaTreeResponse, data: areas })(),
    ),
    offContractHandler(SPOTS, 'get', (request) => {
      const number = Number(new URL(request.url).searchParams.get('page'));
      return contractResponse(
        SPOTS,
        'get',
        200,
        pageResponse(spots.slice(number * 2, number * 2 + 2), {
          number,
          size: 2,
          totalElements: spots.length,
          totalPages: 2,
        }),
      )();
    }),
  );
  return api;
}

function show({ search = '', canEdit = false } = {}) {
  const session = { getCsrfToken: () => undefined, onRefused: vi.fn() };
  const client = createApiClient({ session });
  const cache = createQueryClient();
  // The retry rules have their own tests; here a failure should show at once.
  cache.setDefaultOptions({ queries: { retry: false } });
  const router = createMemoryRouter(
    [
      {
        path: '/parking',
        element: <ParkingPage client={client} canEdit={canEdit} timeZone="America/New_York" />,
      },
    ],
    { initialEntries: [`/parking${search}`] },
  );
  const user = userEvent.setup();
  const view = render(
    <AppTheme>
      <QueryClientProvider client={cache}>
        <main>
          <RouterProvider router={router} />
        </main>
      </QueryClientProvider>
    </AppTheme>,
  );
  return { user, router, cache, ...view };
}

const spotReads = () =>
  receivedRequests()
    .map(({ url }) => new URL(url))
    .filter(({ pathname }) => pathname === SPOTS)
    .map(({ search }) => search);

const areaButton = (name: string) => screen.getByRole('button', { name });
const spotLink = (code: string) => screen.findByRole('link', { name: code });

describe('ParkingPage', () => {
  it('lists the spots of all areas beside the area tree', async () => {
    fakeApi();
    const { container } = show();

    await spotLink('A1');
    expect(areaButton('All areas')).toHaveAttribute('aria-current', 'true');
    expect(spotReads()).toEqual(['?page=0']);
    expect(screen.queryByRole('link', { name: /^View area/ })).not.toBeInTheDocument();
    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });

  it('lists the spots of the chosen area from its first page and keeps it in the address', async () => {
    fakeApi();
    const { user, router, container } = show({ search: '?page=1' });
    await spotLink('A3');

    await user.click(areaButton('Row A'));

    await spotLink('A1');
    expect(router.state.location.search).toBe('?area=ROW_A');
    expect(spotReads().at(-1)).toBe('?areaCode=ROW_A&page=0');
    expect(screen.getByRole('link', { name: 'View area Row A' })).toHaveAttribute(
      'href',
      '/parking/areas/ROW_A',
    );
    await expect(findAxeViolations(container)).resolves.toEqual([]);

    await user.click(areaButton('All areas'));
    expect(router.state.location.search).toBe('');
  });

  it('keeps the page of the list in the address, and reads both from it', async () => {
    fakeApi();
    const { user, router } = show({ search: '?area=APRON-1' });
    await spotLink('A1');

    await user.click(screen.getByRole('button', { name: 'Next' }));

    await spotLink('A3');
    expect(router.state.location.search).toBe('?area=APRON-1&page=1');
    expect(areaButton('Main apron')).toHaveAttribute('aria-current', 'true');
    expect(spotReads()).toEqual(['?areaCode=APRON-1&page=0', '?areaCode=APRON-1&page=1']);

    await act(() => router.navigate(-1));
    await spotLink('A1');
  });

  it.each(['NONE', 'row_a', ''])(
    'says that the area %j is not known, without asking for its spots',
    async (code) => {
      fakeApi();
      const { container } = show({ search: `?area=${code}&page=1` });

      expect(await screen.findByText('This parking area is not known.')).toBeInTheDocument();
      expect(areaButton('All areas')).toBeInTheDocument();
      expect(spotReads()).toEqual([]);
      await expect(findAxeViolations(container)).resolves.toEqual([]);
    },
  );

  it.each(['abc', '1.5', '-1', '1e1', '', '9'.repeat(30)])(
    'uses the first page for the page number %j',
    async (value) => {
      fakeApi();
      show({ search: `?page=${value}` });

      await spotLink('A1');
      expect(spotReads()).toEqual(['?page=0']);
    },
  );

  it('puts the area list first, and above the spot list below the width of a desktop', async () => {
    fakeApi();
    show();
    const spot = await spotLink('A1');

    const areaList = areaButton('All areas');
    expect(areaList.compareDocumentPosition(spot)).toBe(Node.DOCUMENT_POSITION_FOLLOWING);
    const columns = areaList.closest('ul')!.parentElement!.parentElement!;
    const rules = Array.from(document.styleSheets)
      .flatMap((sheet) => Array.from(sheet.cssRules))
      .map((rule) => rule.cssText)
      .filter((text) => [...columns.classList].some((name) => text.includes(`.${name}`)));
    expect(rules.find((text) => text.includes('min-width: 0px'))).toContain(
      'flex-direction: column',
    );
    expect(rules.find((text) => text.includes('min-width: 1200px'))).toContain(
      'flex-direction: row',
    );
  });

  it.each([
    [true, ['/parking/new-area', '/parking/new-spot']],
    [false, []],
  ])('with canEdit %s, offers the links %j', async (canEdit, links) => {
    fakeApi();
    show({ search: '?area=ROW_A', canEdit });
    await spotLink('A1');

    const offered = screen
      .queryAllByRole('link', { name: /^New/ })
      .map((link) => link.getAttribute('href'));
    expect(offered).toEqual(links);
  });

  it.each([
    [true, ['/parking/new-area']],
    [false, []],
  ])('says that there is no area, and with canEdit %s offers %j', async (canEdit, links) => {
    fakeApi([]);
    const { container } = show({ canEdit });

    expect(await screen.findByText('There are no parking areas yet.')).toBeInTheDocument();
    expect(screen.queryAllByRole('link').map((link) => link.getAttribute('href'))).toEqual(links);
    expect(screen.queryByRole('button')).not.toBeInTheDocument();
    expect(spotReads()).toEqual([]);
    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });

  it('says that the areas could not be loaded, and reads them again on Retry', async () => {
    const api = fakeApi();
    api.failing = true;
    const { user, container } = show();

    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('The parking areas could not be loaded.');
    expect(alert).toHaveTextContent('Request ID:');
    await expect(findAxeViolations(container)).resolves.toEqual([]);

    api.failing = false;
    await user.click(screen.getByRole('button', { name: 'Retry' }));
    await spotLink('A1');
  });

  it('keeps the areas and says they may be out of date when a later read fails', async () => {
    const api = fakeApi();
    const { cache } = show();
    await spotLink('A1');

    api.failing = true;
    await act(() => cache.refetchQueries({ queryKey: ['parking', 'areas'] }));

    expect(await screen.findByText(/This data may be out of date/)).toBeInTheDocument();
    expect(areaButton('Main apron')).toBeInTheDocument();
  });
});
