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
import { VisitHistoryPage } from './VisitHistoryPage';

const LIST = '/api/v1/aircraft-visits';

const departed: ExampleVisit = {
  ...onRampVisit,
  visitId: '11',
  tailNumber: 'N11AA',
  status: 'DEPARTED',
  actualDepartureAt: '2026-08-10T15:00:00Z',
};
const cancelled: ExampleVisit = {
  ...onRampVisit,
  visitId: '12',
  tailNumber: 'N12BB',
  status: 'CANCELLED',
  parkingSpotCode: null,
  actualArrivalAt: null,
  estimatedDepartureAt: null,
};

/** An API with the given visits, one to a page. */
function fakeApi(visits: ExampleVisit[] = [departed, cancelled]) {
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
        visitListResponse(visits.slice(number, number + 1), {
          number,
          size: 1,
          totalElements: visits.length,
        }),
      )();
    }),
  );
  return api;
}

function show(search = '') {
  const session = { getCsrfToken: () => undefined, onRefused: vi.fn() };
  const client = createApiClient({ session });
  const cache = createQueryClient();
  // The retry rules have their own tests; here a failure should show at once.
  cache.setDefaultOptions({ queries: { retry: false } });
  const router = createMemoryRouter(
    [
      {
        path: '/visits/history',
        element: <VisitHistoryPage client={client} timeZone="America/New_York" />,
      },
    ],
    { initialEntries: [`/visits/history${search}`] },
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
const sent = () => Object.fromEntries(reads().at(-1)!);
const visitLink = (tailNumber: string) => screen.findByRole('link', { name: tailNumber });
const tailField = () => screen.getByRole('textbox', { name: 'Tail number' });
const dateField = (range: 'Arrival' | 'Departure', end: 'From' | 'To') =>
  within(screen.getByRole('group', { name: `${range} dates (America/New_York)` })).getByLabelText(
    end,
  );
const apply = () => screen.getByRole('button', { name: 'Apply filters' });

const TAIL_ERROR = /^Enter the whole tail number/;
const RANGE_ERROR = 'The end date must not be before the start date.';

describe('VisitHistoryPage', () => {
  it('reads the ended visits, the last changed first, and links to them', async () => {
    fakeApi();
    const { container } = show();

    expect(await visitLink('N11AA')).toHaveAttribute('href', '/visits/11');
    expect(reads()[0].getAll('status')).toEqual(['DEPARTED', 'CANCELLED']);
    expect(reads()[0].getAll('sort')).toEqual(['updatedAt,desc']);
    expect(screen.getByRole('link', { name: 'Active visits' })).toHaveAttribute('href', '/visits');
    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });

  it('shows the actual times, and marks an estimated one', async () => {
    fakeApi();
    const { user } = show();
    const cells = async (tailNumber: string) =>
      within((await visitLink(tailNumber)).closest('tr')!)
        .getAllByRole('cell')
        .map((cell) => cell.textContent);

    expect(await cells('N11AA')).toEqual([
      'N11AA',
      'Departed',
      'Aug 9, 2026, 10:07 EDT / 14:07Z',
      'Aug 10, 2026, 11:00 EDT / 15:00Z',
    ]);

    await user.click(screen.getByRole('button', { name: 'Next' }));

    expect(await cells('N12BB')).toEqual([
      'N12BB',
      'Cancelled',
      'Aug 9, 2026, 10:15 EDT / 14:15Z (estimated)',
      'Not recorded',
    ]);
  });

  it('applies the filters on confirming, from the first page, and keeps them in the address', async () => {
    fakeApi();
    const { user, router } = show('?page=1');
    await visitLink('N12BB');

    await user.type(tailField(), ' n172sp ');
    await user.click(screen.getByRole('combobox', { name: 'Status' }));
    await user.click(screen.getByRole('option', { name: 'Cancelled' }));
    await user.type(dateField('Arrival', 'From'), '2026-08-01');
    await user.type(dateField('Arrival', 'To'), '2026-08-01');
    await user.type(dateField('Departure', 'To'), '2026-08-09');
    expect(reads()).toHaveLength(1);

    await user.click(apply());

    await visitLink('N11AA');
    const filters = {
      tailNumber: 'N172SP',
      status: 'CANCELLED',
      arrivalDateFrom: '2026-08-01',
      arrivalDateTo: '2026-08-01',
      departureDateTo: '2026-08-09',
    };
    expect(Object.fromEntries(new URLSearchParams(router.state.location.search))).toEqual(filters);
    expect(sent()).toEqual({ ...filters, page: '0', size: '25', sort: 'updatedAt,desc' });
    expect(tailField()).toHaveValue('N172SP');
    expect(apply()).toHaveFocus();

    await act(() => router.navigate(-1));
    await visitLink('N12BB');
    expect(tailField()).toHaveValue('');
    expect(dateField('Arrival', 'From')).toHaveValue('');
  });

  it('keeps the page in the address', async () => {
    fakeApi();
    const { user, router } = show('?departureDateFrom=2026-08-01');
    await visitLink('N11AA');

    await user.click(screen.getByRole('button', { name: 'Next' }));

    await visitLink('N12BB');
    expect(router.state.location.search).toBe('?departureDateFrom=2026-08-01&page=1');
    expect(sent()).toMatchObject({ departureDateFrom: '2026-08-01', page: '1' });
  });

  it('says that the next page is loading until its visits are there', async () => {
    const api = fakeApi();
    const { user } = show();
    await visitLink('N11AA');
    const status = screen.getByRole('status');
    expect(status).toHaveTextContent('1 to 1 of 2');

    let release = () => {};
    api.held = new Promise<void>((resolve) => {
      release = resolve;
    });
    const next = screen.getByRole('button', { name: 'Next' });
    await user.click(next);

    expect(status).toHaveTextContent('Loading page 2');
    expect(screen.getByRole('link', { name: 'N11AA' })).toBeInTheDocument();
    expect(next).toHaveFocus();

    release();
    await visitLink('N12BB');
    expect(status).toHaveTextContent('2 to 2 of 2');
    expect(next).toHaveFocus();
  });

  it.each(['N', '-N1', 'N 172', 'N172SP*', 'N'.repeat(13)])(
    'reports the typed tail number %j at the field and sends no request',
    async (value) => {
      fakeApi();
      const { user, container } = show();
      await visitLink('N11AA');

      await user.type(tailField(), `${value}{Enter}`);

      expect(tailField()).toHaveAccessibleDescription(TAIL_ERROR);
      expect(tailField()).toBeInvalid();
      expect(screen.queryByRole('table')).not.toBeInTheDocument();
      expect(reads()).toHaveLength(1);
      await expect(findAxeViolations(container)).resolves.toEqual([]);
    },
  );

  it('reports a tail number of the address at the field and sends no request', async () => {
    fakeApi();
    const { user } = show('?tailNumber=N_1');

    expect(tailField()).toHaveAccessibleDescription(TAIL_ERROR);
    expect(tailField()).toHaveValue('N_1');
    expect(reads()).toEqual([]);

    await user.clear(tailField());
    await user.type(tailField(), 'ab{Enter}');
    await visitLink('N11AA');
    expect(sent()).toMatchObject({ tailNumber: 'AB' });
  });

  it.each(['Arrival', 'Departure'] as const)(
    'reports an %s range that ends before it starts, and sends no request',
    async (range) => {
      fakeApi();
      const { user, container } = show();
      await visitLink('N11AA');

      await user.type(dateField(range, 'From'), '2026-08-09');
      await user.type(dateField(range, 'To'), '2026-08-08');
      await user.click(apply());

      expect(dateField(range, 'To')).toHaveAccessibleDescription(RANGE_ERROR);
      expect(reads()).toHaveLength(1);
      await expect(findAxeViolations(container)).resolves.toEqual([]);
    },
  );

  it('reports a reversed range of the address at the field and sends no request', () => {
    fakeApi();
    show('?arrivalDateFrom=2026-08-09&arrivalDateTo=2026-08-08');

    expect(dateField('Arrival', 'To')).toHaveAccessibleDescription(RANGE_ERROR);
    expect(reads()).toEqual([]);
  });

  it.each([
    'status=ON_RAMP',
    'status=departed',
    'arrivalDateFrom=2026-02-30',
    'arrivalDateTo=yesterday',
    'departureDateFrom=0000-01-01',
    'departureDateTo=2026-13-01',
    'page=abc',
    'page=-1',
    'page=99999999999',
    'tailNumber=+',
  ])('ignores %s in the address', async (search) => {
    fakeApi();
    show(`?${search}`);

    await visitLink('N11AA');
    expect([...reads()[0].keys()].sort()).toEqual(['page', 'size', 'sort', 'status', 'status']);
    expect(reads()[0].get('page')).toBe('0');
  });

  it.each([
    ['', 'No visit has departed or been cancelled yet.'],
    ['?status=DEPARTED', 'No departed or cancelled visit matches these filters.'],
  ])('with no visit for %j, says %j', async (search, message) => {
    fakeApi([]);
    const { container } = show(search);

    expect(await screen.findByText(message)).toBeInTheDocument();
    expect(screen.queryByRole('table')).not.toBeInTheDocument();
    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });

  it('says that the history could not be loaded, and reads it again on Retry', async () => {
    const api = fakeApi();
    api.failing = true;
    const { user } = show();

    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('The visit history could not be loaded.');
    expect(alert).toHaveTextContent('Request ID:');

    api.failing = false;
    await user.click(screen.getByRole('button', { name: 'Retry' }));
    await visitLink('N11AA');
  });

  it('keeps the visits and says they may be out of date when a later read fails', async () => {
    const api = fakeApi();
    const { cache } = show();
    await visitLink('N11AA');

    api.failing = true;
    await act(() => cache.refetchQueries());

    expect(await screen.findByText(/This data may be out of date/)).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'N11AA' })).toBeInTheDocument();
  });
});
