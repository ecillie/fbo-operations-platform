import { type QueryKey, QueryClientProvider, QueryObserver } from '@tanstack/react-query';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { HttpResponse } from 'msw';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { describe, expect, it, vi } from 'vitest';

import { createApiClient, createQueryClient } from '../../api';
import { AppTheme } from '../../shared';
import { findAxeViolations } from '../../shared/testing/axe';
import { offContractHandler, receivedRequests, server } from '../../shared/testing/server';
import { type ExampleVisit, onRampVisit, visitDetailResponse } from '../../shared/testing/visits';
import { visitKeys } from './queries';
import { VisitPage } from './VisitPage';

const VISIT = '/api/v1/aircraft-visits/{visitId}';
const meta = { requestId: '0198a6c1-2f31-7b0e-8a44-0242ac120002' };

const visitIn = (status: ExampleVisit['status']): ExampleVisit => ({
  ...onRampVisit,
  status,
  parkingSpotCode: status === 'ON_RAMP' ? 'A1' : null,
  actualArrivalAt: status === 'ON_RAMP' ? onRampVisit.actualArrivalAt : null,
});

function errorAnswer(status: number, code: string, message: string) {
  return () =>
    HttpResponse.json({ error: { status, code, message, ...meta, retryable: false } }, { status });
}

const lost = () => HttpResponse.error();

/** The server's visit, which the test may change under the page. */
function fakeVisit(first: ExampleVisit) {
  const api = {
    visit: first,
    read: () => HttpResponse.json(visitDetailResponse(api.visit)) as Response,
  };
  server.use(offContractHandler(VISIT, 'get', () => api.read()));
  return api;
}

/** Answers one step, after making the change it brings to the server's visit. */
function onStep(
  api: ReturnType<typeof fakeVisit>,
  step: 'inbound' | 'arrival' | 'parking' | 'departure' | 'cancellation',
  change: Partial<ExampleVisit>,
  answer?: () => Response,
) {
  server.use(
    offContractHandler(`${VISIT}/${step}`, 'post', () => {
      api.visit = { ...api.visit, ...change };
      return answer ? answer() : HttpResponse.json({ data: api.visit, meta });
    }),
  );
}

function show({
  canEdit = true,
  alsoRefetch,
}: { canEdit?: boolean; alsoRefetch?: readonly QueryKey[] } = {}) {
  const client = createApiClient({
    session: { getCsrfToken: () => 'a'.repeat(64), onRefused: vi.fn() },
  });
  const cache = createQueryClient();
  // The retry rules have their own tests; here a failure should show at once.
  cache.setDefaultOptions({ queries: { retry: false } });
  const router = createMemoryRouter(
    [
      {
        path: '/visits/:visitId',
        element: (
          <VisitPage
            client={client}
            visitId="1842"
            timeZone="America/New_York"
            canEdit={canEdit}
            alsoRefetch={alsoRefetch}
            renderSpotPicker={({ onChange }) => (
              <button type="button" onClick={() => onChange({ spotCode: 'B2', passesOver: null })}>
                Pick B2
              </button>
            )}
          />
        ),
      },
      { path: '/visits', element: <h1>Visits</h1> },
    ],
    { initialEntries: ['/visits/1842'] },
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
  const readAgain = () => cache.invalidateQueries({ queryKey: visitKeys.detail('1842') });
  return { user, router, cache, readAgain, ...view };
}

const STEPS = [
  'Mark inbound',
  'Record arrival',
  'Change spot',
  'Record departure',
  'Cancel visit',
  'Edit estimates',
];
const button = (name: string) => screen.getByRole('button', { name });
const offered = () => STEPS.filter((name) => screen.queryByRole('button', { name }));
const loaded = () => screen.findByRole('heading', { name: 'Visit of N172SP' });
const dialog = () => screen.queryByRole('dialog');
const unknownText = () => screen.findByText(/may or may not have happened/);

describe('VisitPage', () => {
  it.each([
    ['EXPECTED', ['Mark inbound', 'Cancel visit', 'Edit estimates']],
    ['INBOUND', ['Record arrival', 'Cancel visit', 'Edit estimates']],
    ['ON_RAMP', ['Change spot', 'Record departure', 'Edit estimates']],
    ['DEPARTED', []],
    ['CANCELLED', []],
  ] as const)('offers the steps of a visit that is %s', async (status, steps) => {
    fakeVisit(visitIn(status));
    const { container } = show();
    await loaded();

    expect(offered()).toEqual(steps);
    expect(await findAxeViolations(container)).toEqual([]);
  });

  it('shows the data and no steps to a worker who may only read', async () => {
    fakeVisit(visitIn('ON_RAMP'));
    show({ canEdit: false });
    await loaded();

    expect(screen.getByText('A1, Stand 1')).toBeInTheDocument();
    expect(offered()).toEqual([]);
  });

  it('marks a visit inbound on one click', async () => {
    const api = fakeVisit(visitIn('EXPECTED'));
    onStep(api, 'inbound', { status: 'INBOUND' });
    const { user } = show();
    await loaded();

    await user.click(button('Mark inbound'));

    expect(await screen.findByRole('button', { name: 'Record arrival' })).toBeEnabled();
    expect(dialog()).not.toBeInTheDocument();
    expect(screen.getByText('Inbound')).toBeInTheDocument();
  });

  it('names the status of a visit that moved on before a one-click step', async () => {
    const api = fakeVisit(visitIn('EXPECTED'));
    onStep(
      api,
      'inbound',
      { status: 'CANCELLED' },
      errorAnswer(409, 'VISIT_STATE_CONFLICT', 'The visit has changed.'),
    );
    const { user } = show();
    await loaded();

    await user.click(button('Mark inbound'));

    expect(
      await screen.findByText(/Its status is now Cancelled, so it was not marked inbound/),
    ).toBeInTheDocument();
    expect(screen.getByText('Cancelled')).toBeInTheDocument();
    expect(offered()).toEqual([]);
  });

  it('closes a refused form that no longer fits, and names the current status', async () => {
    const api = fakeVisit(visitIn('INBOUND'));
    onStep(
      api,
      'cancellation',
      { status: 'ON_RAMP', parkingSpotCode: 'A1' },
      errorAnswer(409, 'VISIT_STATE_CONFLICT', 'The visit has changed.'),
    );
    const { user } = show();
    await loaded();

    await user.click(button('Cancel visit'));
    await user.click(button('Cancel visit'));

    expect(await screen.findByText(/Its status is now On ramp/)).toBeInTheDocument();
    expect(dialog()).not.toBeInTheDocument();
    expect(screen.getByText('On ramp')).toBeInTheDocument();
    expect(offered()).toEqual(['Change spot', 'Record departure', 'Edit estimates']);
  });

  it.each(['Record departure', 'Edit estimates'])(
    'closes the form of %s when a read shows that the visit ended',
    async (step) => {
      const api = fakeVisit(visitIn('ON_RAMP'));
      const { user, readAgain } = show();
      await loaded();
      await user.click(button(step));

      api.visit = visitIn('DEPARTED');
      await readAgain();

      expect(await screen.findByText(/Its status is now Departed/)).toBeInTheDocument();
      expect(dialog()).not.toBeInTheDocument();
    },
  );

  it('says that nothing was saved when the visit ended before the estimates were sent', async () => {
    const api = fakeVisit(visitIn('ON_RAMP'));
    const { user } = show();
    await loaded();
    await user.click(button('Edit estimates'));

    api.visit = visitIn('DEPARTED');
    await user.click(button('Save'));

    expect(
      await screen.findByText(/ended meanwhile and nothing was saved\. Its status is now Departed/),
    ).toBeInTheDocument();
    expect(dialog()).not.toBeInTheDocument();
    expect(receivedRequests().filter(({ method }) => method === 'PUT')).toEqual([]);
  });

  it('offers only Retry and Discard while a result is unknown, also after the form closes', async () => {
    const api = fakeVisit(visitIn('ON_RAMP'));
    onStep(api, 'departure', {}, lost);
    const { user, router, readAgain } = show();
    await loaded();

    await user.click(button('Record departure'));
    await user.click(button('Record departure'));
    await unknownText();
    await user.click(button('Close'));

    await unknownText();
    expect(button('Retry')).toBeEnabled();
    expect(button('Discard')).toBeEnabled();
    expect(offered()).toEqual([]);
    expect(screen.getByText('On ramp')).toBeInTheDocument();

    void router.navigate('/visits');
    expect(await screen.findByRole('dialog', { name: 'Leave this page?' })).toBeInTheDocument();
    await user.click(button('Stay'));
    await waitFor(() => expect(dialog()).not.toBeInTheDocument());

    await user.click(button('Discard'));
    expect(offered()).toEqual(['Change spot', 'Record departure', 'Edit estimates']);

    api.visit = visitIn('DEPARTED');
    await readAgain();
    expect(
      await screen.findByText('The visit now shows what the discarded request asked for.'),
    ).toBeInTheDocument();
  });

  it.each([
    ['move', 'ON_RAMP', 'parking', ['Change spot', 'Pick B2', 'Move aircraft']],
    ['cancellation', 'INBOUND', 'cancellation', ['Cancel visit', 'Cancel visit']],
  ] as const)(
    'keeps Retry and Discard for an unknown %s after its form closes',
    async (_name, status, step, presses) => {
      const api = fakeVisit(visitIn(status));
      onStep(api, step, {}, lost);
      const { user } = show();
      await loaded();

      for (const name of presses) {
        await user.click(button(name));
      }
      await unknownText();
      await user.click(button('Close'));

      await unknownText();
      expect(dialog()).not.toBeInTheDocument();
      expect(button('Retry')).toBeEnabled();
      expect(button('Discard')).toBeEnabled();
      expect(offered()).toEqual([]);
    },
  );

  it.each(['Close', 'Cancel', 'Escape', 'Save', 'a late Save', 'a read that ends the visit'])(
    'warns about typed estimates when leaving, until the form is closed by %s',
    async (way) => {
      const api = fakeVisit(visitIn('ON_RAMP'));
      server.use(
        offContractHandler(VISIT, 'put', () => HttpResponse.json({ data: api.visit, meta })),
      );
      const { user, router, readAgain } = show();
      await loaded();
      await user.click(button('Edit estimates'));
      await user.type(screen.getByRole('textbox', { name: 'Notes' }), 'Tow bar');

      void router.navigate('/visits');
      expect(await screen.findByRole('dialog', { name: 'Leave this page?' })).toHaveTextContent(
        'What you typed is not saved. If you leave, it is lost.',
      );
      await user.click(button('Stay'));
      await waitFor(() => expect(screen.queryByText('Leave this page?')).not.toBeInTheDocument());

      if (way === 'Escape') {
        await user.keyboard('{Escape}');
      } else if (way === 'a read that ends the visit') {
        api.visit = visitIn('DEPARTED');
        await readAgain();
      } else if (way === 'a late Save') {
        api.visit = visitIn('DEPARTED');
        await user.click(button('Save'));
      } else {
        await user.click(button(way));
      }
      await waitFor(() => expect(dialog()).not.toBeInTheDocument());

      await router.navigate('/visits');
      expect(await screen.findByRole('heading', { name: 'Visits' })).toBeInTheDocument();
    },
  );

  it('reads the other sections again after a confirmed step', async () => {
    const api = fakeVisit(visitIn('EXPECTED'));
    onStep(api, 'inbound', { status: 'INBOUND' });
    const { user, cache } = show({ alsoRefetch: [['spots']] });
    const readSpots = vi.fn(() => Promise.resolve([]));
    const unsubscribe = new QueryObserver(cache, {
      queryKey: ['spots'],
      queryFn: readSpots,
    }).subscribe(() => {});
    await loaded();
    expect(readSpots).toHaveBeenCalledTimes(1);

    await user.click(button('Mark inbound'));

    await waitFor(() => expect(readSpots).toHaveBeenCalledTimes(2));
    unsubscribe();
  });

  it('keeps the unknown result of a one-click step, and says why its retry failed', async () => {
    const api = fakeVisit(visitIn('EXPECTED'));
    onStep(api, 'inbound', {}, lost);
    const { user } = show();
    await loaded();

    await user.click(button('Mark inbound'));
    await unknownText();
    expect(offered()).toEqual([]);

    onStep(api, 'inbound', {}, errorAnswer(403, 'ACCESS_DENIED', 'You may not do this.'));
    await user.click(button('Retry'));

    expect(
      await screen.findByText('The last retry did not get through: You may not do this.'),
    ).toBeInTheDocument();
    expect(offered()).toEqual([]);
  });

  it('forgets a refusal when its form is closed', async () => {
    const api = fakeVisit(visitIn('ON_RAMP'));
    onStep(api, 'departure', {}, errorAnswer(422, 'ACTUAL_TIME_IN_FUTURE', 'Not in the future.'));
    const { user } = show();
    await loaded();

    await user.click(button('Record departure'));
    await user.click(button('Record departure'));
    expect(await screen.findByRole('alert')).toHaveTextContent('Not in the future.');
    await user.click(button('Close'));

    expect(screen.queryByText('Not in the future.')).not.toBeInTheDocument();
    await user.click(button('Record departure'));
    expect(screen.queryByText('Not in the future.')).not.toBeInTheDocument();
  });

  it('closes the form on a confirmed move, and opens it ready for the next one', async () => {
    const api = fakeVisit(visitIn('ON_RAMP'));
    onStep(api, 'parking', { parkingSpotCode: 'B2' });
    const { user } = show();
    await loaded();

    await user.click(button('Change spot'));
    await user.click(button('Pick B2'));
    await user.click(button('Move aircraft'));

    await waitFor(() => expect(dialog()).not.toBeInTheDocument());
    expect(screen.getByText(/^B2/)).toBeInTheDocument();
    await user.click(button('Change spot'));
    expect(button('Move aircraft')).toBeEnabled();
  });

  it('records an arrival with the chosen spot', async () => {
    const api = fakeVisit(visitIn('INBOUND'));
    onStep(api, 'arrival', { status: 'ON_RAMP', parkingSpotCode: 'B2' });
    const { user } = show();
    await loaded();

    await user.click(button('Record arrival'));
    fireEvent.click(button('Pick B2'));
    await user.click(button('Park aircraft'));

    expect(await screen.findByRole('button', { name: 'Change spot' })).toBeEnabled();
    expect(dialog()).not.toBeInTheDocument();
  });

  it('says that a visit does not exist, with a way back', async () => {
    fakeVisit(onRampVisit).read = errorAnswer(404, 'AIRCRAFT_VISIT_NOT_FOUND', 'Not found.');
    show();

    expect(await screen.findByText('This visit does not exist.')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Back to active visits' })).toHaveAttribute(
      'href',
      '/visits',
    );
  });

  it('keeps the visit on screen when a refresh fails, and says it may be out of date', async () => {
    const api = fakeVisit(onRampVisit);
    const { readAgain } = show();
    await loaded();

    api.read = errorAnswer(500, 'INTERNAL_ERROR', 'Broken.');
    await readAgain();

    expect(await screen.findByText(/may be out of date/)).toBeInTheDocument();
    expect(screen.getByText('A1, Stand 1')).toBeInTheDocument();
  });
});
