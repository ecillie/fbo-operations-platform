import { onlineManager, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { HttpResponse } from 'msw';
import { useState } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { createApiClient, createQueryClient, type Schemas } from '../../api';
import { AppTheme } from '../../shared';
import { findAxeViolations } from '../../shared/testing/axe';
import { offContractHandler, receivedRequests, server } from '../../shared/testing/server';
import { onRampVisit, visitDetailResponse } from '../../shared/testing/visits';
import { type EstimatesOutcome, EstimatesForm } from './EstimatesForm';

type Visit = Schemas['AircraftVisit'];

const VISIT = '/api/v1/aircraft-visits/{visitId}';
const { meta } = visitDetailResponse();
const MESSAGES: Record<EstimatesOutcome, string> = {
  saved: 'The estimates were saved.',
  cancelled: 'Cancelled.',
  ended: 'The visit has ended, so nothing was saved.',
};
const ORDER = 'The estimated departure must be after the estimated arrival.';

const refusal = (status: number, code: string) => () =>
  HttpResponse.json(
    { error: { code, message: 'Not done.', retryable: false, ...meta } },
    { status },
  );

/** Serves one visit that a test can change, and records each save. */
function serve(save?: () => Response | undefined) {
  const state: { visit: Visit; reads: number; bodies: unknown[] } = {
    visit: onRampVisit,
    reads: 0,
    bodies: [],
  };
  server.use(
    offContractHandler(VISIT, 'get', () => {
      state.reads += 1;
      return HttpResponse.json(visitDetailResponse(state.visit));
    }),
    offContractHandler(VISIT, 'put', async (request) => {
      const body = (await request.json()) as Partial<Visit>;
      state.bodies.push(body);
      return save?.() ?? HttpResponse.json({ data: { ...state.visit, ...body }, meta });
    }),
  );
  return state;
}

function show(visit: Visit = onRampVisit) {
  const client = createApiClient({
    session: { getCsrfToken: () => 'a'.repeat(64), onRefused: vi.fn() },
  });
  const onUnsavedChange = vi.fn<(unsaved: boolean) => void>();
  // A small page: it takes the form away and says what became of it.
  function Page() {
    const [outcome, setOutcome] = useState<EstimatesOutcome>();
    return outcome ? (
      <p role="status">{MESSAGES[outcome]}</p>
    ) : (
      <EstimatesForm
        client={client}
        visit={visit}
        timeZone="America/New_York"
        onClose={setOutcome}
        onUnsavedChange={onUnsavedChange}
      />
    );
  }
  const view = render(
    <AppTheme>
      <QueryClientProvider client={createQueryClient()}>
        <main>
          <Page />
        </main>
      </QueryClientProvider>
    </AppTheme>,
  );
  return { ...view, onUnsavedChange, user: userEvent.setup() };
}

const arrival = () => screen.getByLabelText(/^Estimated arrival \(America\/New_York\)/);
const departure = () => screen.getByLabelText(/^Estimated departure \(America\/New_York\)/);
const notes = () => screen.getByRole('textbox', { name: 'Notes' });
const button = (name: string) => screen.getByRole('button', { name });
const type = (input: HTMLElement, value: string) => fireEvent.change(input, { target: { value } });
const sent = () => receivedRequests().filter(({ method }) => method !== 'GET');

/** Opens the form and types a note. */
async function edit(save?: () => Response | undefined) {
  const state = serve(save);
  const view = show();
  await view.user.type(notes(), 'Needs a tug');
  return { ...view, state };
}

const typed = {
  estimatedArrivalAt: onRampVisit.estimatedArrivalAt,
  estimatedDepartureAt: onRampVisit.estimatedDepartureAt,
  notes: 'Needs a tug',
};

afterEach(() => {
  onlineManager.setOnline(true);
});

describe('EstimatesForm', () => {
  it('opens with the visit in airport time and passes the axe check', async () => {
    const { container, onUnsavedChange } = show();

    expect(arrival()).toHaveValue('2026-08-09T10:15');
    expect(departure()).toHaveValue('2026-08-10T12:00');
    expect(notes()).toHaveValue('');
    expect(onUnsavedChange).not.toHaveBeenCalled();
    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });

  it('reads the visit again, sends the typed values, and closes', async () => {
    const { user, state, onUnsavedChange } = await edit();
    type(departure(), '2026-08-10T13:30');
    expect(onUnsavedChange).toHaveBeenLastCalledWith(true);

    await user.click(button('Save'));

    expect(await screen.findByText(MESSAGES.saved)).toBeInTheDocument();
    expect(receivedRequests().map(({ method }) => method)).toEqual(['GET', 'PUT']);
    expect(state.bodies).toEqual([{ ...typed, estimatedDepartureAt: '2026-08-10T17:30:00Z' }]);
    expect(onUnsavedChange).toHaveBeenLastCalledWith(false);
  });

  it('sends empty notes as null', async () => {
    const state = serve();
    state.visit = { ...onRampVisit, notes: 'Old note' };
    const { user } = show(state.visit);
    await user.clear(notes());

    await user.click(button('Save'));

    expect(await screen.findByText(MESSAGES.saved)).toBeInTheDocument();
    expect(state.bodies).toEqual([{ ...typed, notes: null }]);
  });

  it('closes on Cancel, sending nothing', async () => {
    const { user, onUnsavedChange } = await edit();

    await user.click(button('Cancel'));

    expect(screen.getByText(MESSAGES.cancelled)).toBeInTheDocument();
    expect(onUnsavedChange).toHaveBeenLastCalledWith(false);
    expect(receivedRequests()).toEqual([]);
  });

  it.each([
    ['no arrival', '', '2026-08-10T12:00', 'Estimated arrival: Enter a date and time.'],
    ['no departure', '2026-08-09T10:15', '', 'Estimated departure: Enter a date and time.'],
    ['equal times', '2026-08-09T10:15', '2026-08-09T10:15', ORDER],
    ['reversed times', '2026-08-10T12:00', '2026-08-09T10:15', ORDER],
  ])('says what is wrong with %s, sending nothing', async (_, from, to, message) => {
    const { user } = show();
    type(arrival(), from);
    type(departure(), to);

    await user.click(button('Save'));

    const summary = screen.getByRole('alert');
    expect(within(summary).getByRole('link', { name: message })).toBeInTheDocument();
    expect(summary).toHaveFocus();
    expect(receivedRequests()).toEqual([]);
  });

  it.each([
    ['the first half of a pair', '\ud83d'],
    ['the second half of a pair', '\ude00'],
    ['NUL', '\0'],
  ])('refuses %s in the notes, reading and sending nothing', async (_, character) => {
    const { user } = show();
    type(notes(), `a${character}b`);

    await user.click(button('Save'));

    expect(notes()).toHaveAccessibleDescription(
      /The notes hold a character that cannot be saved\./,
    );
    expect(notes()).toBeInvalid();
    expect(screen.getByRole('alert')).toHaveFocus();
    expect(receivedRequests()).toEqual([]);
  });

  it('lists a problem of the notes after those of the times', async () => {
    const { user } = show();
    type(notes(), '\0');
    type(departure(), '');

    await user.click(button('Save'));

    const links = within(screen.getByRole('alert')).getAllByRole('link');
    expect(links.map(({ textContent }) => textContent)).toEqual([
      'Estimated departure: Enter a date and time.',
      'The notes hold a character that cannot be saved.',
    ]);
  });

  it('accepts a whole pair in the notes', async () => {
    const state = serve();
    const { user } = show();
    type(notes(), 'Tug \u{1f600}');

    await user.click(button('Save'));

    expect(await screen.findByText(MESSAGES.saved)).toBeInTheDocument();
    expect(state.bodies).toEqual([{ ...typed, notes: 'Tug \u{1f600}' }]);
  });

  it('sends nothing when the visit changed, until Save anyway', async () => {
    const { user, state, container } = await edit();
    state.visit = { ...state.visit, estimatedDepartureAt: '2026-08-10T18:00:00Z' };

    await user.click(button('Save'));

    const row = await screen.findByRole('row', { name: /^Estimated departure/ });
    expect(within(row).getByText(/14:00 EDT/)).toBeInTheDocument();
    expect(screen.queryByRole('row', { name: /^Notes/ })).not.toBeInTheDocument();
    expect(sent()).toEqual([]);
    await expect(findAxeViolations(container)).resolves.toEqual([]);

    await user.click(button('Save anyway'));

    expect(await screen.findByText(MESSAGES.saved)).toBeInTheDocument();
    expect(state.bodies).toEqual([typed]);
  });

  it('shows the new values on Take the new version, sending nothing', async () => {
    const { user, state, onUnsavedChange } = await edit();
    state.visit = { ...state.visit, notes: 'Fuel first' };

    await user.click(button('Save'));
    await user.click(await screen.findByRole('button', { name: 'Take the new version' }));

    expect(notes()).toHaveValue('Fuel first');
    expect(arrival()).toHaveFocus();
    expect(onUnsavedChange).toHaveBeenLastCalledWith(false);
    expect(sent()).toEqual([]);
  });

  it('saves without asking when something outside the form changed', async () => {
    const { user, state } = await edit();
    state.visit = { ...state.visit, parkingSpotCode: 'B2' };

    await user.click(button('Save'));

    expect(await screen.findByText(MESSAGES.saved)).toBeInTheDocument();
    expect(state.bodies).toEqual([typed]);
  });

  it.each(['DEPARTED', 'CANCELLED'] as const)(
    'closes without sending when the visit is %s meanwhile',
    async (status) => {
      const { user, state } = await edit();
      state.visit = { ...state.visit, status };

      await user.click(button('Save'));

      expect(await screen.findByText(MESSAGES.ended)).toBeInTheDocument();
      expect(sent()).toEqual([]);
    },
  );

  it('closes when the server says that the visit has ended', async () => {
    const { user } = await edit(refusal(409, 'VISIT_STATE_CONFLICT'));

    await user.click(button('Save'));

    expect(await screen.findByText(MESSAGES.ended)).toBeInTheDocument();
  });

  it('reads the visit again after a lost answer and offers no retry', async () => {
    const { user, state } = await edit(() => HttpResponse.error());

    await user.click(button('Save'));

    expect(await screen.findByText(/may or may not have happened/)).toBeInTheDocument();
    await waitFor(() => expect(state.reads).toBe(2));
    expect(screen.queryByRole('button', { name: 'Retry' })).not.toBeInTheDocument();
    expect(notes()).toHaveValue('Needs a tug');
    expect(sent()).toHaveLength(1);
  });

  it('saves again without asking when the save with the lost answer took effect', async () => {
    const answers = [() => HttpResponse.error(), refusal(409, 'CONCURRENT_MODIFICATION')];
    const { user, state } = await edit(() => answers.shift()?.());
    await user.click(button('Save'));
    await screen.findByText(/may or may not have happened/);
    state.visit = { ...state.visit, ...typed };

    await user.type(notes(), ' at 9');
    await user.click(button('Save'));

    await screen.findByText('Nothing was saved. You can send the form again.');
    const again = { ...typed, notes: 'Needs a tug at 9' };
    expect(state.bodies).toEqual([typed, again]);

    // The form now compares with the visit as the lost save left it.
    await user.click(button('Save'));

    expect(await screen.findByText(MESSAGES.saved)).toBeInTheDocument();
    expect(state.bodies).toEqual([typed, again, again]);
  });

  it('asks after a lost answer when the visit holds something other than what was sent', async () => {
    const { user, state } = await edit(() => HttpResponse.error());
    await user.click(button('Save'));
    await screen.findByText(/may or may not have happened/);
    state.visit = { ...state.visit, ...typed, estimatedDepartureAt: '2026-08-10T18:00:00Z' };

    await user.click(button('Save'));

    const row = await screen.findByRole('row', { name: /^Estimated departure/ });
    expect(within(row).getByText(/14:00 EDT/)).toBeInTheDocument();
    expect(state.bodies).toEqual([typed]);
  });

  it('forgets the save with the lost answer on Take the new version', async () => {
    const { user, state } = await edit(() => HttpResponse.error());
    await user.click(button('Save'));
    await screen.findByText(/may or may not have happened/);
    state.visit = { ...state.visit, notes: 'Fuel first' };
    await user.click(button('Save'));
    await user.click(await screen.findByRole('button', { name: 'Take the new version' }));
    expect(notes()).toHaveValue('Fuel first');

    // Someone else sets exactly the values that the lost save sent.
    state.visit = { ...state.visit, ...typed };
    await user.click(button('Save'));

    const row = await screen.findByRole('row', { name: /^Notes/ });
    expect(within(row).getByText('Needs a tug')).toBeInTheDocument();
    expect(state.bodies).toEqual([typed]);
  });

  it('forgets the save with the lost answer once another save is sent', async () => {
    const answers = [() => HttpResponse.error(), refusal(409, 'CONCURRENT_MODIFICATION')];
    const { user, state } = await edit(() => answers.shift()?.());
    await user.click(button('Save'));
    await screen.findByText(/may or may not have happened/);
    await user.type(notes(), ' at 9');
    await user.click(button('Save'));
    await screen.findByText('Nothing was saved. You can send the form again.');

    // Someone else sets exactly the values that the lost save sent.
    state.visit = { ...state.visit, ...typed };
    await user.click(button('Save'));

    const row = await screen.findByRole('row', { name: /^Notes/ });
    expect(within(row).getByText('Needs a tug')).toBeInTheDocument();
    expect(state.bodies).toEqual([typed, { ...typed, notes: 'Needs a tug at 9' }]);
  });

  it('keeps the values after a clash with another change, to be sent again', async () => {
    const { user, state } = await edit(refusal(409, 'CONCURRENT_MODIFICATION'));

    await user.click(button('Save'));

    expect(
      await screen.findByText('Nothing was saved. You can send the form again.'),
    ).toBeInTheDocument();
    expect(notes()).toHaveValue('Needs a tug');

    await user.click(button('Save'));

    await waitFor(() => expect(state.bodies).toEqual([typed, typed]));
  });

  it('shows the order refusal of the server at the estimated departure', async () => {
    const { user } = await edit(refusal(422, 'VISIT_TIME_ORDER_INVALID'));

    await user.click(button('Save'));

    expect(await screen.findByRole('link', { name: ORDER })).toBeInTheDocument();
    expect(departure()).toHaveAccessibleDescription(ORDER);
  });

  it('sends nothing and says so when the visit cannot be read', async () => {
    const { user } = await edit();
    server.use(offContractHandler(VISIT, 'get', refusal(403, 'ACCESS_DENIED')));

    await user.click(button('Save'));

    expect(await screen.findByText(/Nothing was saved, because/)).toBeInTheDocument();
    expect(sent()).toEqual([]);
  });

  it('reads and sends at once while the browser reports no connection', async () => {
    const { user, state } = await edit();
    onlineManager.setOnline(false);

    await user.click(button('Save'));

    expect(await screen.findByText(MESSAGES.saved)).toBeInTheDocument();
    expect(state.bodies).toEqual([typed]);
  });
});
