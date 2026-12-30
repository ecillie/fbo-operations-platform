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
  areaPreferencesResponse,
  areaResponse,
  areaTreeResponse,
  jetCategory,
  pageResponse,
} from '../../shared/testing/parking';
import {
  contractHandler,
  networkFailureHandler,
  offContractHandler,
  receivedRequests,
  server,
} from '../../shared/testing/server';
import { AreaPage } from './AreaPage';

const { meta } = areaResponse;
const AREA = '/api/v1/parking-areas/{areaCode}';
const CLOSE = `${AREA}/deactivate`;
const REOPEN = `${AREA}/activate`;

type Area = Schemas['ParkingArea'];

const refusal = (status: number, code: string, details?: Record<string, string>) => ({
  error: { status, code, message: 'No.', retryable: false, details, ...meta },
});

/** Serves one area that a test can change, with what the page reads beside it. */
function serve(changes: Partial<Area> = {}) {
  const state: { area: Area; reads: number } = {
    area: { ...areaResponse.data, ...changes },
    reads: 0,
  };
  server.use(
    offContractHandler(AREA, 'get', () => {
      state.reads += 1;
      return HttpResponse.json({ data: state.area, meta });
    }),
    contractHandler('/api/v1/parking-areas', 'get', 200, areaTreeResponse),
    contractHandler(`${AREA}/preferences`, 'get', 200, areaPreferencesResponse),
    contractHandler('/api/v1/aircraft-categories', 'get', 200, pageResponse([jetCategory])),
  );
  return state;
}

/** Records each save and answers it with the area as saved, unless `answer` gives another answer. */
function serveSave(answer?: () => Response | undefined) {
  const bodies: unknown[] = [];
  server.use(
    offContractHandler(AREA, 'put', async (request) => {
      const body = (await request.json()) as Partial<Area>;
      bodies.push(body);
      return answer?.() ?? HttpResponse.json({ data: { ...areaResponse.data, ...body }, meta });
    }),
  );
  return bodies;
}

function show({ canEdit = true }: { canEdit?: boolean } = {}) {
  const client = createApiClient({
    session: { getCsrfToken: () => 'a'.repeat(64), onRefused: vi.fn() },
  });
  const router = createMemoryRouter(
    [
      {
        path: '/parking/areas/:code',
        element: <AreaPage client={client} code="APRON-1" canEdit={canEdit} />,
      },
      { path: '/parking', element: <h1>Parking</h1> },
    ],
    { initialEntries: ['/parking/areas/APRON-1'] },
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
  await view.user.type(input, 'North apron');
  return view;
}

const typed = { parentAreaCode: null, name: 'North apron', notes: null };

const sent = () => receivedRequests().filter(({ method }) => method !== 'GET');

describe('AreaPage', () => {
  it('shows the data, the form and the preferences, and passes the axe check', async () => {
    serve();
    const { container } = show();

    expect(await screen.findByRole('heading', { level: 1, name: 'Main apron' })).toBeVisible();
    expect(await screen.findByRole('textbox', { name: /^Name/ })).toHaveValue('Main apron');
    expect(await screen.findByRole('textbox', { name: 'Rank for Jet' })).toHaveValue('2');
    expect(screen.getByText('Open')).toBeInTheDocument();
    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });

  it('shows nothing that changes the area to someone who cannot edit', async () => {
    serve({ notes: 'By the fence' });
    const { container } = show({ canEdit: false });

    expect(await screen.findByRole('table')).toBeInTheDocument();
    expect(screen.getByText('By the fence')).toBeInTheDocument();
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

  it('shows a not-found message with a link back to Parking for an unknown code', async () => {
    server.use(contractHandler(AREA, 'get', 404, refusal(404, 'PARKING_AREA_NOT_FOUND')));
    server.use(contractHandler('/api/v1/parking-areas', 'get', 200, areaTreeResponse));
    const { user } = show();

    expect(
      await screen.findByText('There is no parking area with the code APRON-1.'),
    ).toBeInTheDocument();
    await user.click(screen.getByRole('link', { name: 'Back to Parking' }));

    expect(screen.getByRole('heading', { name: 'Parking' })).toBeInTheDocument();
  });

  it('reads the area again before it saves, and lets the person leave afterwards', async () => {
    const state = serve();
    const bodies = serveSave();
    const { user, router } = await edit();
    const reads = state.reads;

    await user.click(saveButton());

    expect(await screen.findByText('Saved')).toBeInTheDocument();
    expect(bodies).toEqual([typed]);
    expect(state.reads).toBeGreaterThan(reads);
    const methods = receivedRequests().map(({ method }) => method);
    expect(methods.slice(0, methods.indexOf('PUT'))).toContain('GET');
    expect(nameField()).toHaveValue('North apron');

    await act(() => router.navigate('/parking'));

    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });

  it('warns before leaving with unsaved values', async () => {
    serve();
    const { router } = await edit();

    await act(() => router.navigate('/parking'));

    expect(screen.getByRole('dialog', { name: 'Leave this page?' })).toBeInTheDocument();
  });

  it('sends nothing when the area changed, until Save anyway', async () => {
    const state = serve();
    const bodies = serveSave(() =>
      HttpResponse.json(refusal(409, 'CONCURRENT_MODIFICATION'), { status: 409 }),
    );
    const { user, container } = await edit();
    state.area = { ...state.area, notes: 'Resurfaced' };

    await user.click(saveButton());

    const row = await screen.findByRole('row', { name: /^Notes/ });
    expect(within(row).getByText('Resurfaced')).toBeInTheDocument();
    expect(screen.queryByRole('row', { name: /^Name/ })).not.toBeInTheDocument();
    expect(sent()).toEqual([]);
    await expect(findAxeViolations(container)).resolves.toEqual([]);

    await user.click(screen.getByRole('button', { name: 'Save anyway' }));

    expect(
      await screen.findByText('Nothing was saved. You can send the form again.'),
    ).toBeInTheDocument();
    expect(bodies).toEqual([typed]);

    // The same change is not asked about twice.
    await user.click(saveButton());

    await waitFor(() => expect(bodies).toHaveLength(2));
    expect(screen.queryByRole('button', { name: 'Save anyway' })).not.toBeInTheDocument();
  });

  it('shows the new record in the form on Take the new version, sending nothing', async () => {
    const state = serve();
    const { user, router } = await edit();
    state.area = { ...state.area, name: 'South apron' };

    await user.click(saveButton());
    await user.click(await screen.findByRole('button', { name: 'Take the new version' }));

    expect(nameField()).toHaveValue('South apron');
    expect(screen.queryByRole('table', { name: 'Changed fields' })).not.toBeInTheDocument();
    expect(sent()).toEqual([]);

    await act(() => router.navigate('/parking'));

    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });

  it('saves without asking when something outside the form changed', async () => {
    const state = serve();
    const bodies = serveSave();
    const { user } = await edit();
    state.area = { ...state.area, active: false, open: false };

    await user.click(saveButton());

    expect(await screen.findByText('Saved')).toBeInTheDocument();
    expect(bodies).toEqual([typed]);
  });

  it('sends nothing and says so when the area cannot be read again', async () => {
    serve();
    const { user } = await edit();
    server.use(contractHandler(AREA, 'get', 403, refusal(403, 'ACCESS_DENIED')));

    await user.click(saveButton());

    expect(await screen.findByText(/Nothing was saved, because/)).toBeInTheDocument();
    expect(sent()).toEqual([]);
    expect(nameField()).toHaveValue('North apron');
  });

  it('shows a lost answer to a save as unknown', async () => {
    serve();
    server.use(networkFailureHandler(AREA, 'put'));
    const { user } = await edit();

    await user.click(saveButton());

    expect(await screen.findByText(/may or may not have happened/)).toBeInTheDocument();
    expect(screen.queryByText('Saved')).not.toBeInTheDocument();
  });

  it('saves again without asking when the save with the lost answer took effect', async () => {
    const state = serve();
    const bodies = serveSave(() => {
      if (bodies.length > 1) {
        return undefined;
      }
      state.area = { ...state.area, ...typed };
      return HttpResponse.error();
    });
    const { user } = await edit();
    await user.click(saveButton());
    await screen.findByText(/may or may not have happened/);

    await user.type(nameField(), ' 2');
    await user.click(saveButton());

    expect(await screen.findByText('Saved')).toBeInTheDocument();
    expect(bodies).toEqual([typed, { ...typed, name: 'North apron 2' }]);

    // The area still answers with the first save, as if someone had put those values back.
    await user.click(saveButton());

    expect(await screen.findByRole('button', { name: 'Save anyway' })).toBeInTheDocument();
    expect(bodies).toHaveLength(2);
  });

  it('asks after a lost answer when the area holds something other than what was sent', async () => {
    const state = serve();
    const bodies = serveSave(() => HttpResponse.error());
    const { user } = await edit();
    await user.click(saveButton());
    await screen.findByText(/may or may not have happened/);
    state.area = { ...state.area, ...typed, notes: 'Resurfaced' };

    await user.click(saveButton());

    const row = await screen.findByRole('row', { name: /^Notes/ });
    expect(within(row).getByText('Resurfaced')).toBeInTheDocument();
    expect(bodies).toEqual([typed]);
  });

  it('forgets the save with the lost answer on Take the new version', async () => {
    const state = serve();
    const bodies = serveSave(() => HttpResponse.error());
    const { user } = await edit();
    await user.click(saveButton());
    await screen.findByText(/may or may not have happened/);
    state.area = { ...state.area, name: 'South apron' };
    await user.click(saveButton());
    await user.click(await screen.findByRole('button', { name: 'Take the new version' }));
    expect(nameField()).toHaveValue('South apron');

    // Someone else sets exactly the values that the lost save sent.
    state.area = { ...state.area, ...typed };
    await user.click(saveButton());

    const row = await screen.findByRole('row', { name: /^Name/ });
    expect(within(row).getByText('North apron')).toBeInTheDocument();
    expect(bodies).toEqual([typed]);
  });

  it('closes and reopens on one click, showing the new state once confirmed', async () => {
    const state = serve();
    let confirm = () => {};
    const confirmed = new Promise<void>((resolve) => {
      confirm = resolve;
    });
    server.use(
      offContractHandler(CLOSE, 'post', async () => {
        await confirmed;
        state.area = { ...state.area, active: false, open: false };
        return HttpResponse.json({ data: state.area, meta });
      }),
      offContractHandler(REOPEN, 'post', () => {
        state.area = { ...state.area, active: true, open: true };
        return HttpResponse.json({ data: state.area, meta });
      }),
    );
    const { user } = show();

    await user.click(await screen.findByRole('button', { name: 'Close area' }));

    await waitFor(() => expect(sent()).toHaveLength(1));
    expect(screen.getByText('Open')).toBeInTheDocument();
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();

    confirm();

    expect(await screen.findByText('Closed')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Reopen area' }));

    expect(await screen.findByText('Open')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Close area' })).toHaveFocus();
  });

  it('names the occupied spots when the area cannot be closed', async () => {
    serve();
    server.use(
      contractHandler(
        CLOSE,
        'post',
        409,
        refusal(409, 'PARKING_SPOT_OCCUPIED', { parkingSpotCodes: 'A1,A2' }),
      ),
    );
    const { user } = show();

    await user.click(await screen.findByRole('button', { name: 'Close area' }));

    expect(await screen.findByRole('alert')).toHaveTextContent(
      'The area cannot be closed while aircraft stand on these spots: A1, A2.',
    );
    expect(screen.getByText('Open')).toBeInTheDocument();
  });

  it('shows a lost answer to closing as unknown and reads the area again', async () => {
    const state = serve();
    server.use(networkFailureHandler(CLOSE, 'post'));
    const { user } = show();
    await screen.findByRole('textbox', { name: /^Name/ });
    const reads = state.reads;

    await user.click(screen.getByRole('button', { name: 'Close area' }));

    expect(await screen.findByText(/may or may not have happened/)).toBeInTheDocument();
    await waitFor(() => expect(state.reads).toBeGreaterThan(reads));
    expect(screen.getByText('Open')).toBeInTheDocument();
  });
});
