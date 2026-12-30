import { QueryClientProvider } from '@tanstack/react-query';
import { act, render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { describe, expect, it, vi } from 'vitest';

import { createApiClient, createQueryClient } from '../../api';
import { AppTheme } from '../../shared';
import { findAxeViolations } from '../../shared/testing/axe';
import { contractResponse } from '../../shared/testing/contract';
import { offContractHandler, receivedRequests, server } from '../../shared/testing/server';
import { refusal } from '../../shared/testing/session';
import { type ExampleVisit, onRampVisit, visitListResponse } from '../../shared/testing/visits';
import { ActiveVisitsPage } from './ActiveVisitsPage';

const LIST = '/api/v1/aircraft-visits';

const inbound: ExampleVisit = {
  ...onRampVisit,
  visitId: '11',
  tailNumber: 'N11AA',
  status: 'INBOUND',
  parkingSpotCode: null,
  actualArrivalAt: null,
  estimatedDepartureAt: null,
};
const expected: ExampleVisit = {
  ...inbound,
  visitId: '12',
  tailNumber: 'N12BB',
  status: 'EXPECTED',
  estimatedArrivalAt: null,
};

/** An API with the given visits, so many to a page. */
function fakeApi(visits: ExampleVisit[] = [onRampVisit, inbound, expected], size = 25) {
  const api = { failing: false, held: Promise.resolve() };
  server.use(
    offContractHandler(LIST, 'get', async (request) => {
      await api.held;
      if (api.failing) {
        return contractResponse(LIST, 'get', 503, refusal(503, 'DATABASE_UNAVAILABLE'))();
      }
      const number = Number(new URL(request.url).searchParams.get('page'));
      return contractResponse(
        LIST,
        'get',
        200,
        visitListResponse(visits.slice(number * size, (number + 1) * size), {
          number,
          size,
          totalElements: visits.length,
        }),
      )();
    }),
  );
  return api;
}

function show(search = '', { canEdit = true } = {}) {
  const session = { getCsrfToken: () => undefined, onRefused: vi.fn() };
  const client = createApiClient({ session });
  const cache = createQueryClient();
  // The retry rules have their own tests; here a failure should show at once.
  cache.setDefaultOptions({ queries: { retry: false } });
  const router = createMemoryRouter(
    [
      {
        path: '/visits',
        element: <ActiveVisitsPage client={client} canEdit={canEdit} timeZone="America/New_York" />,
      },
    ],
    { initialEntries: [`/visits${search}`] },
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

const reads = () => receivedRequests().map(({ url }) => new URL(url).searchParams);
const visitLink = (tailNumber: string) => screen.findByRole('link', { name: tailNumber });
const tailField = () => screen.getByRole('textbox', { name: 'Tail number' });
const statusField = () => screen.getByRole('combobox', { name: 'Status' });
const rows = () =>
  screen
    .getAllByRole('row')
    .slice(1)
    .map((row) =>
      within(row)
        .getAllByRole('cell')
        .map((cell) => cell.textContent),
    );

describe('ActiveVisitsPage', () => {
  it('lists the active visits by estimated arrival, with times in airport time', async () => {
    fakeApi();
    const { container } = show();

    expect(await visitLink('N172SP')).toHaveAttribute('href', '/visits/1842');
    expect(reads()[0].getAll('status')).toEqual(['EXPECTED', 'INBOUND', 'ON_RAMP']);
    expect(reads()[0].getAll('sort')).toEqual(['estimatedArrivalAt,asc']);
    expect(rows()).toEqual([
      [
        'N172SP',
        'On ramp',
        'A1',
        'Aug 9, 2026, 10:15 EDT / 14:15Z',
        'Aug 10, 2026, 12:00 EDT / 16:00Z',
      ],
      ['N11AA', 'Inbound', 'No spot', 'Aug 9, 2026, 10:15 EDT / 14:15Z', 'Not known'],
      ['N12BB', 'Expected', 'No spot', 'Not known', 'Not known'],
    ]);
    expect(screen.getByRole('link', { name: 'Visit history' })).toHaveAttribute(
      'href',
      '/visits/history',
    );
    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });

  it.each([
    [true, 1],
    [false, 0],
  ])('when canEdit is %s, offers New visit %i times', async (canEdit, count) => {
    fakeApi();
    show('', { canEdit });
    await visitLink('N172SP');

    const links = screen.queryAllByRole('link', { name: 'New visit' });
    expect(links).toHaveLength(count);
    for (const link of links) {
      expect(link).toHaveAttribute('href', '/visits/new');
    }
  });

  it('applies the filters on confirming, from the first page, and keeps them in the address', async () => {
    fakeApi([onRampVisit, inbound], 1);
    const { user, router } = show('?page=1');
    await visitLink('N11AA');

    await user.type(tailField(), ' n172sp ');
    await user.click(statusField());
    await user.click(screen.getByRole('option', { name: 'Inbound' }));
    expect(reads()).toHaveLength(1);

    await user.click(screen.getByRole('button', { name: 'Apply filters' }));

    await visitLink('N172SP');
    expect(router.state.location.search).toBe('?tailNumber=N172SP&status=INBOUND');
    expect(reads().at(-1)!.getAll('status')).toEqual(['INBOUND']);
    expect(reads().at(-1)!.get('tailNumber')).toBe('N172SP');
    expect(reads().at(-1)!.get('page')).toBe('0');
    expect(tailField()).toHaveValue('N172SP');

    await act(() => router.navigate(-1));
    await visitLink('N11AA');
    expect(tailField()).toHaveValue('');
  });

  it('shows the filters and the page that the address names', async () => {
    fakeApi([onRampVisit, inbound], 1);
    show('?status=ON_RAMP&tailNumber=N172SP&page=1');

    await visitLink('N11AA');
    expect(tailField()).toHaveValue('N172SP');
    expect(statusField()).toHaveTextContent('On ramp');
    expect(reads()[0].getAll('status')).toEqual(['ON_RAMP']);
    expect(reads()[0].get('tailNumber')).toBe('N172SP');
    expect(reads()[0].get('page')).toBe('1');
  });

  it('keeps the page in the address', async () => {
    fakeApi([onRampVisit, inbound], 1);
    const { user, router } = show('?status=INBOUND');
    await visitLink('N172SP');

    await user.click(screen.getByRole('button', { name: 'Next' }));

    await visitLink('N11AA');
    expect(router.state.location.search).toBe('?status=INBOUND&page=1');
  });

  it('says that the next page is loading until its visits are there', async () => {
    const api = fakeApi([onRampVisit, inbound], 1);
    const { user } = show();
    await visitLink('N172SP');
    const status = screen.getByRole('status');
    expect(status).toHaveTextContent('1 to 1 of 2');

    let release = () => {};
    api.held = new Promise<void>((resolve) => {
      release = resolve;
    });
    const next = screen.getByRole('button', { name: 'Next' });
    await user.click(next);

    expect(status).toHaveTextContent('Loading page 2');
    expect(screen.getByRole('link', { name: 'N172SP' })).toBeInTheDocument();
    expect(next).toHaveFocus();

    release();
    await visitLink('N11AA');
    expect(status).toHaveTextContent('2 to 2 of 2');
    expect(next).toHaveFocus();
  });

  it.each(['status=DEPARTED', 'status=inbound', 'page=abc', 'page=1.5', 'page=99999999999'])(
    'ignores %s in the address',
    async (search) => {
      fakeApi();
      show(`?${search}`);

      await visitLink('N172SP');
      expect(reads()[0].getAll('status')).toEqual(['EXPECTED', 'INBOUND', 'ON_RAMP']);
      expect(reads()[0].get('page')).toBe('0');
    },
  );

  it('reports a typed tail number that is not whole at the field and sends no request', async () => {
    fakeApi();
    const { user, container } = show();
    await visitLink('N172SP');

    await user.type(tailField(), 'N{Enter}');

    expect(tailField()).toHaveAccessibleDescription(/^Enter the whole tail number/);
    expect(tailField()).toBeInvalid();
    expect(screen.queryByRole('table')).not.toBeInTheDocument();
    expect(reads()).toHaveLength(1);
    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });

  it('reports a tail number of the address at the field and sends no request', () => {
    fakeApi();
    show('?tailNumber=N_1');

    expect(tailField()).toHaveAccessibleDescription(/^Enter the whole tail number/);
    expect(tailField()).toHaveValue('N_1');
    expect(reads()).toEqual([]);
  });

  it.each([
    ['', 'No visit is expected, inbound or on the ramp.'],
    ['?status=INBOUND', 'No expected, inbound or on-ramp visit matches these filters.'],
  ])('with no visit for %j, says %j', async (search, message) => {
    fakeApi([]);
    const { container } = show(search);

    expect(await screen.findByText(message)).toBeInTheDocument();
    expect(screen.queryByRole('table')).not.toBeInTheDocument();
    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });

  it('says that the visits could not be loaded, and reads them again on Retry', async () => {
    const api = fakeApi();
    api.failing = true;
    const { user } = show();

    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('The active visits could not be loaded.');

    api.failing = false;
    await user.click(screen.getByRole('button', { name: 'Retry' }));
    await visitLink('N172SP');
  });

  it('keeps the rows and says they may be out of date when a later read fails', async () => {
    const api = fakeApi();
    const { cache } = show();
    await visitLink('N172SP');

    api.failing = true;
    await act(() => cache.refetchQueries());

    expect(await screen.findByText(/This data may be out of date/)).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'N172SP' })).toBeInTheDocument();
  });
});
