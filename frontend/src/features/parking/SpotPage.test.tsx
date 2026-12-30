import { QueryClientProvider } from '@tanstack/react-query';
import { act, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { HttpResponse } from 'msw';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { describe, expect, it, vi } from 'vitest';

import { createApiClient, createQueryClient, type Schemas } from '../../api';
import { AppTheme } from '../../shared';
import { findAxeViolations } from '../../shared/testing/axe';
import {
  areaTreeResponse,
  jetCategory,
  pageResponse,
  spotPreferencesResponse,
  spotResponse,
} from '../../shared/testing/parking';
import {
  contractHandler,
  networkFailureHandler,
  offContractHandler,
  receivedRequests,
  server,
} from '../../shared/testing/server';
import { SpotPage } from './SpotPage';

const { meta } = spotResponse;
const SPOT = '/api/v1/parking-spots/{spotCode}';
const TAKE_OUT = `${SPOT}/take-out-of-service`;
const RETURN = `${SPOT}/return-to-service`;

type Spot = Schemas['ParkingSpot'];

const refusal = (status: number, code: string, details?: Record<string, string>) => ({
  error: { status, code, message: 'No.', retryable: false, details, ...meta },
});

/** Serves one spot that a test can change, with what the page reads beside it. */
function serve(changes: Partial<Spot> = {}) {
  const state: { spot: Spot; reads: number } = {
    spot: { ...(spotResponse.data as Spot), ...changes },
    reads: 0,
  };
  server.use(
    offContractHandler(SPOT, 'get', () => {
      state.reads += 1;
      return HttpResponse.json({ data: state.spot, meta });
    }),
    contractHandler('/api/v1/parking-areas', 'get', 200, areaTreeResponse),
    contractHandler(`${SPOT}/preferences`, 'get', 200, spotPreferencesResponse),
    contractHandler('/api/v1/aircraft-categories', 'get', 200, pageResponse([jetCategory])),
  );
  return state;
}

/** Records each save and answers it with the spot as saved, unless `answer` is given. */
function serveSave(answer?: () => Response) {
  const bodies: unknown[] = [];
  server.use(
    offContractHandler(SPOT, 'put', async (request) => {
      const body = (await request.json()) as Partial<Spot>;
      bodies.push(body);
      return answer?.() ?? HttpResponse.json({ data: { ...spotResponse.data, ...body }, meta });
    }),
  );
  return bodies;
}

function show({
  canEdit = true,
  renderOccupant,
}: { canEdit?: boolean; renderOccupant?: (spot: Spot) => string } = {}) {
  const client = createApiClient({
    session: { getCsrfToken: () => 'a'.repeat(64), onRefused: vi.fn() },
  });
  const router = createMemoryRouter(
    [
      {
        path: '/parking/spots/:code',
        element: (
          <SpotPage client={client} code="A1" canEdit={canEdit} renderOccupant={renderOccupant} />
        ),
      },
      { path: '/parking', element: <h1>Parking</h1> },
    ],
    { initialEntries: ['/parking/spots/A1'] },
  );
  const user = userEvent.setup();
  const view = render(
    <AppTheme>
      <QueryClientProvider client={createQueryClient()}>
        <main>
          <RouterProvider router={router} />
        </main>
      </QueryClientProvider>
    </AppTheme>,
  );
  return { ...view, router, user };
}

const nameField = () => screen.getByRole('textbox', { name: /^Name/ });
const saveButton = () => screen.getByRole('button', { name: /^Save$/ });

/** Opens the page and types a new name into the form. */
async function edit() {
  const view = show();
  const input = await screen.findByRole('textbox', { name: /^Name/ });
  await view.user.clear(input);
  await view.user.type(input, 'North stand');
  return view;
}

const typed = { areaCode: 'APRON-1', name: 'North stand', notes: null };

const sent = () => receivedRequests().filter(({ method }) => method !== 'GET');

describe('SpotPage', () => {
  it('shows the data, the form and the preferences, and passes the axe check', async () => {
    serve();
    const { container } = show();

    expect(await screen.findByRole('heading', { level: 1, name: 'Stand A1' })).toBeVisible();
    expect(await screen.findByRole('textbox', { name: /^Name/ })).toHaveValue('Stand A1');
    expect(await screen.findByRole('textbox', { name: 'Rank for Jet' })).toHaveValue('1');
    expect(screen.getByText('In service')).toBeInTheDocument();
    expect(screen.getByText('Not occupied')).toBeInTheDocument();
    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });

  it('shows nothing that changes the spot to someone who cannot edit', async () => {
    serve({ notes: 'By the fence', occupied: true, available: false });
    const { container } = show({ canEdit: false, renderOccupant: () => 'N123AB' });

    expect(await screen.findByRole('table')).toBeInTheDocument();
    expect(screen.getByText('By the fence')).toBeInTheDocument();
    expect(screen.getByText('In service')).toBeInTheDocument();
    expect(screen.getByText('Occupied')).toBeInTheDocument();
    expect(screen.getByText('N123AB')).toBeInTheDocument();
    expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
    expect(screen.queryByRole('button')).not.toBeInTheDocument();
    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });

  it.each([
    ['None for missing notes', null, 'None'],
    ['None for empty notes', '', 'None'],
    ['None for notes of only whitespace', ' \n ', 'None'],
    ['notes with text as they were written', ' By the fence\nGate 2 ', ' By the fence\nGate 2 '],
  ])('shows %s', async (_, notes, shown) => {
    serve({ notes });
    show({ canEdit: false });

    const term = await screen.findByText('Notes', { selector: 'dt' });
    expect(term.nextElementSibling?.textContent).toBe(shown);
  });

  it('says that a free spot in service is unavailable because of a closed area', async () => {
    serve({ available: false });
    show();

    expect(
      await screen.findByText(
        'In service, but not available because its area or an area above it is closed',
      ),
    ).toBeInTheDocument();
  });

  it('shows a not-found message with a link back to Parking for an unknown code', async () => {
    server.use(contractHandler(SPOT, 'get', 404, refusal(404, 'PARKING_SPOT_NOT_FOUND')));
    server.use(contractHandler('/api/v1/parking-areas', 'get', 200, areaTreeResponse));
    const { user } = show();

    expect(
      await screen.findByText('There is no parking spot with the code A1.'),
    ).toBeInTheDocument();
    await user.click(screen.getByRole('link', { name: 'Back to Parking' }));

    expect(screen.getByRole('heading', { name: 'Parking' })).toBeInTheDocument();
  });

  it('reads the spot again before it saves, and lets the person leave afterwards', async () => {
    const state = serve();
    const bodies = serveSave();
    const { user, router } = await edit();
    const reads = state.reads;

    await user.click(saveButton());

    expect(await screen.findByText('Saved')).toBeInTheDocument();
    expect(bodies).toEqual([typed]);
    expect(state.reads).toBeGreaterThan(reads);
    expect(nameField()).toHaveValue('North stand');

    await act(() => router.navigate('/parking'));

    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });

  it('warns before leaving with unsaved values', async () => {
    serve();
    const { router } = await edit();

    await act(() => router.navigate('/parking'));

    expect(screen.getByRole('dialog', { name: 'Leave this page?' })).toBeInTheDocument();
  });

  it('sends nothing when the spot changed, until Save anyway', async () => {
    const state = serve();
    const bodies = serveSave();
    const { user, container } = await edit();
    state.spot = { ...state.spot, areaCode: 'ROW_A' };

    await user.click(saveButton());

    const row = await screen.findByRole('row', { name: /^Area/ });
    expect(within(row).getByText('Main apron / Row A')).toBeInTheDocument();
    expect(sent()).toEqual([]);
    await expect(findAxeViolations(container)).resolves.toEqual([]);

    await user.click(screen.getByRole('button', { name: 'Save anyway' }));

    expect(await screen.findByText('Saved')).toBeInTheDocument();
    expect(bodies).toEqual([typed]);
  });

  it('shows the new record in the form on Take the new version, sending nothing', async () => {
    const state = serve();
    const { user } = await edit();
    state.spot = { ...state.spot, name: 'South stand' };

    await user.click(saveButton());
    await user.click(await screen.findByRole('button', { name: 'Take the new version' }));

    expect(nameField()).toHaveValue('South stand');
    expect(sent()).toEqual([]);
  });

  it('sends nothing and says so when the spot cannot be read again', async () => {
    serve();
    const { user } = await edit();
    server.use(contractHandler(SPOT, 'get', 403, refusal(403, 'ACCESS_DENIED')));

    await user.click(saveButton());

    expect(await screen.findByText(/Nothing was saved, because/)).toBeInTheDocument();
    expect(sent()).toEqual([]);
    expect(nameField()).toHaveValue('North stand');
  });

  it('says that an aircraft stands on the spot when a move is refused', async () => {
    const state = serve();
    serveSave(() => {
      state.spot = { ...state.spot, occupied: true, available: false };
      return HttpResponse.json(refusal(409, 'PARKING_SPOT_OCCUPIED', { parkingSpotCode: 'A1' }), {
        status: 409,
      });
    });
    const { user } = await edit();

    await user.click(saveButton());

    expect(await screen.findByText('Occupied')).toBeInTheDocument();
    expect(screen.getByRole('alert')).toHaveTextContent(
      'An aircraft stands on spot A1, so it cannot move to a closed area. Nothing was changed.',
    );
    expect(nameField()).toHaveValue('North stand');
    expect(screen.queryByText('No.')).not.toBeInTheDocument();
  });

  it('takes out of service and returns on one click, showing the new state once confirmed', async () => {
    const state = serve();
    let confirm = () => {};
    const confirmed = new Promise<void>((resolve) => {
      confirm = resolve;
    });
    server.use(
      offContractHandler(TAKE_OUT, 'post', async () => {
        await confirmed;
        state.spot = { ...state.spot, operationalStatus: 'OUT_OF_SERVICE', available: false };
        return HttpResponse.json({ data: state.spot, meta });
      }),
      offContractHandler(RETURN, 'post', () => {
        state.spot = { ...state.spot, operationalStatus: 'AVAILABLE', available: true };
        return HttpResponse.json({ data: state.spot, meta });
      }),
    );
    const { user } = show();

    await user.click(await screen.findByRole('button', { name: 'Take out of service' }));

    await waitFor(() => expect(sent()).toHaveLength(1));
    expect(screen.getByText('In service')).toBeInTheDocument();
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();

    confirm();

    expect(await screen.findByText('Out of service')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Return to service' }));

    expect(await screen.findByText('In service')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Take out of service' })).toHaveFocus();
  });

  it('shows the refusal and reads the spot again, which stays in service', async () => {
    const state = serve();
    server.use(
      offContractHandler(TAKE_OUT, 'post', () => {
        state.spot = { ...state.spot, occupied: true, available: false };
        return HttpResponse.json(refusal(409, 'PARKING_SPOT_OCCUPIED', { parkingSpotCode: 'A1' }), {
          status: 409,
        });
      }),
    );
    const { user } = show();
    expect(await screen.findByText('Not occupied')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Take out of service' }));

    expect(await screen.findByText('Occupied')).toBeInTheDocument();
    expect(screen.getByRole('alert')).toHaveTextContent(
      'An aircraft stands on spot A1, so it was not taken out of service. Nothing was changed.',
    );
    expect(screen.getByText('In service')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Take out of service' })).toBeInTheDocument();
  });

  it('shows a lost answer to taking out as unknown and reads the spot again', async () => {
    const state = serve();
    server.use(networkFailureHandler(TAKE_OUT, 'post'));
    const { user } = show();
    await screen.findByRole('textbox', { name: /^Name/ });
    const reads = state.reads;

    await user.click(screen.getByRole('button', { name: 'Take out of service' }));

    expect(await screen.findByText(/may or may not have happened/)).toBeInTheDocument();
    await waitFor(() => expect(state.reads).toBeGreaterThan(reads));
    expect(screen.getByText('In service')).toBeInTheDocument();
  });
});
