import { QueryClientProvider } from '@tanstack/react-query';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { HttpResponse } from 'msw';
import { useEffect, useRef } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { createApiClient, createQueryClient, type Schemas } from '../../api';
import { AppTheme } from '../../shared';
import { findAxeViolations } from '../../shared/testing/axe';
import { offContractHandler, receivedRequests, server } from '../../shared/testing/server';
import { onRampVisit, visitDetailResponse } from '../../shared/testing/visits';
import { changeVisitSpotMutation, recordVisitArrivalMutation } from './mutations';
import { PlacementForm, type PlacementPickerProps } from './PlacementForm';
import { useVisitAction } from './useVisitAction';

const meta = { requestId: '0198a6c1-2f31-7b0e-8a44-0242ac120002' };
const session = { getCsrfToken: () => 'a'.repeat(64), onRefused: vi.fn() };
const ARRIVAL = '/api/v1/aircraft-visits/{visitId}/arrival';
const PARKING = '/api/v1/aircraft-visits/{visitId}/parking';

const inbound: Schemas['AircraftVisit'] = {
  ...onRampVisit,
  status: 'INBOUND',
  parkingSpotCode: null,
  actualArrivalAt: null,
};

const confirmed = () => HttpResponse.json({ data: onRampVisit, meta });

function refusal(code: string, message: string, status = 422, details?: object) {
  return () =>
    HttpResponse.json({ error: { code, message, ...meta, retryable: false, details } }, { status });
}

/** Answers in turn; the last answer also serves every later request. */
function serve(path: string, ...answers: (() => Response | Promise<Response>)[]) {
  server.use(
    offContractHandler(path, 'post', () => (answers.length > 1 ? answers.shift()! : answers[0])()),
  );
}

const sentBodies = () => receivedRequests().map(({ body }) => JSON.parse(body) as unknown);

// The preferred spot each of the stand-in's spots passes over.
const PASSES_OVER: Record<string, string | null> = { A1: null, B2: null, C3: 'B2' };

/** Stands in for the picker. Like it, it reports its choice again when it mounts with one. */
function StandInPicker({ id, value, onChange, error }: PlacementPickerProps) {
  const choose = (spotCode: string) =>
    onChange({ spotCode, passesOver: PASSES_OVER[spotCode] ?? null });
  const mounted = useRef(false);
  useEffect(() => {
    if (mounted.current) return;
    mounted.current = true;
    if (value) choose(value);
  });
  return (
    <div>
      <label htmlFor={id}>Parking spot</label>
      <select id={id} value={value ?? ''} onChange={(event) => choose(event.target.value)}>
        <option value="">None</option>
        {Object.keys(PASSES_OVER).map((code) => (
          <option key={code}>{code}</option>
        ))}
      </select>
      {error && <p>{error}</p>}
    </div>
  );
}

const picked = vi.fn<(props: PlacementPickerProps) => void>();
const renderSpotPicker = (props: PlacementPickerProps) => {
  picked(props);
  return <StandInPicker {...props} />;
};

function renderForm(kind: 'arrival' | 'move') {
  const client = createApiClient({ session });
  const cache = createQueryClient();
  const arrival = recordVisitArrivalMutation(client, cache);
  const move = changeVisitSpotMutation(client, cache);

  function Arrival({ detail }: { detail: Schemas['AircraftVisitDetail'] }) {
    const action = useVisitAction(arrival, detail.visit, ({ status }) => status === 'ON_RAMP');
    return (
      <PlacementForm
        kind="arrival"
        detail={detail}
        action={action}
        timeZone="America/New_York"
        renderSpotPicker={renderSpotPicker}
        onClose={() => {}}
      />
    );
  }
  function Move({ detail }: { detail: Schemas['AircraftVisitDetail'] }) {
    const action = useVisitAction(move, detail.visit, () => false);
    return (
      <PlacementForm
        kind="move"
        detail={detail}
        action={action}
        timeZone="America/New_York"
        renderSpotPicker={renderSpotPicker}
        onClose={() => {}}
      />
    );
  }

  const Form = kind === 'arrival' ? Arrival : Move;
  const page = (visit: Schemas['AircraftVisit']) => (
    <AppTheme>
      <QueryClientProvider client={cache}>
        <Form detail={visitDetailResponse(visit).data} />
      </QueryClientProvider>
    </AppTheme>
  );
  const user = userEvent.setup();
  const { rerender } = render(page(kind === 'arrival' ? inbound : onRampVisit));
  return { user, refresh: (visit: Schemas['AircraftVisit']) => rerender(page(visit)) };
}

const time = () => screen.getByLabelText<HTMLInputElement>(/^Arrival time \(America\/New_York\)/);
const spot = () => screen.getByLabelText<HTMLSelectElement>('Parking spot');
const reason = () => screen.getByRole<HTMLTextAreaElement>('textbox', { name: /^Reason for/ });
const noReason = () => screen.queryByRole('textbox', { name: /^Reason for/ });
const button = (name: string) => screen.getByRole('button', { name });
const summary = () => screen.getByRole('alert');
const typeReason = (value: string) => fireEvent.change(reason(), { target: { value } });

afterEach(() => {
  vi.useRealTimers();
  picked.mockClear();
});

describe('arrival', () => {
  it('starts with the current airport time, which can be changed', async () => {
    vi.useFakeTimers({ toFake: ['Date'], now: new Date('2026-08-10T15:52:30Z') });
    serve(ARRIVAL, confirmed);
    const { user } = renderForm('arrival');

    expect(time()).toHaveValue('2026-08-10T11:52');
    expect(picked).toHaveBeenLastCalledWith(
      expect.objectContaining({ categoryCode: 'PISTON', currentSpotCode: null, value: null }),
    );
    expect(noReason()).not.toBeInTheDocument();
    expect(await findAxeViolations(screen.getByRole('dialog'))).toEqual([]);

    fireEvent.change(time(), { target: { value: '2026-08-10T11:40' } });
    await user.selectOptions(spot(), 'B2');
    await user.click(button('Park aircraft'));

    await waitFor(() => expect(button('Park aircraft')).toBeDisabled());
    expect(sentBodies()).toEqual([
      { actualArrivalAt: '2026-08-10T15:40:00Z', parkingSpotCode: 'B2' },
    ]);
    expect(screen.queryByLabelText('Parking spot')).not.toBeInTheDocument();
  });

  it('asks for a time and a spot before sending', async () => {
    const { user } = renderForm('arrival');

    fireEvent.change(time(), { target: { value: '' } });
    await user.click(button('Park aircraft'));

    expect(time()).toHaveAccessibleDescription('Enter the arrival time.');
    expect(summary()).toHaveTextContent('Choose a parking spot.');
    expect(summary()).toHaveFocus();
    expect(receivedRequests()).toHaveLength(0);
  });
});

describe.each([
  ['arrival', 'Park aircraft'],
  ['move', 'Move aircraft'],
] as const)('a cleared choice on %s', (kind, submit) => {
  it('asks for another spot after the picker cleared the chosen one', async () => {
    const { user } = renderForm(kind);

    await user.selectOptions(spot(), 'B2');
    act(() => picked.mock.lastCall?.[0].onChange({ spotCode: null, passesOver: null }));
    expect(spot()).toHaveValue('');
    await user.click(button(submit));

    expect(summary()).toHaveTextContent('Choose another parking spot.');
    expect(summary()).toHaveFocus();
    expect(receivedRequests()).toHaveLength(0);
  });

  it('asks for another spot after the server refused the chosen one', async () => {
    serve(
      kind === 'arrival' ? ARRIVAL : PARKING,
      refusal('PARKING_SPOT_OCCUPIED', 'Refused.', 409),
    );
    const { user } = renderForm(kind);

    await user.selectOptions(spot(), 'B2');
    await user.click(button(submit));
    await waitFor(() => expect(summary()).toHaveTextContent('Spot B2 was just taken'));
    await user.click(button(submit));

    expect(summary()).toHaveTextContent('Choose another parking spot.');
    expect(receivedRequests()).toHaveLength(1);
  });
});

describe('move', () => {
  it('asks for no time', async () => {
    serve(PARKING, confirmed);
    const { user } = renderForm('move');

    expect(screen.queryByLabelText(/time/i)).not.toBeInTheDocument();
    expect(picked).toHaveBeenLastCalledWith(expect.objectContaining({ currentSpotCode: 'A1' }));

    await user.selectOptions(spot(), 'B2');
    await user.click(button('Move aircraft'));

    await waitFor(() => expect(sentBodies()).toEqual([{ parkingSpotCode: 'B2' }]));
  });

  it('asks for a spot, and for another one when the aircraft already stands there', async () => {
    const { user, refresh } = renderForm('move');

    await user.click(button('Move aircraft'));
    expect(summary()).toHaveTextContent('Choose a parking spot.');

    await user.selectOptions(spot(), 'B2');
    // Someone else moved the aircraft to the chosen spot meanwhile.
    refresh({ ...onRampVisit, parkingSpotCode: 'B2' });
    await user.click(button('Move aircraft'));

    expect(summary()).toHaveTextContent(
      'The aircraft already stands on spot B2. Choose another spot.',
    );
    expect(summary()).not.toHaveTextContent('Choose a parking spot.');
    expect(summary()).toHaveFocus();
    expect(receivedRequests()).toHaveLength(0);
  });
});

describe('reason', () => {
  it('appears for a spot that passes over another, and cannot be sent empty', async () => {
    serve(PARKING, confirmed);
    const { user } = renderForm('move');

    await user.selectOptions(spot(), 'C3');
    typeReason('   ');
    await user.click(button('Move aircraft'));
    expect(reason()).toHaveAccessibleDescription('Enter why the preferred spot is passed over.');
    expect(await findAxeViolations(screen.getByRole('dialog'))).toEqual([]);

    typeReason('\u{1F6E9}'.repeat(501));
    await user.click(button('Move aircraft'));
    expect(reason()).toHaveAccessibleDescription('The reason must be 500 characters or fewer.');
    expect(receivedRequests()).toHaveLength(0);

    typeReason(' Fuel truck ');
    await user.click(button('Move aircraft'));
    await waitFor(() =>
      expect(sentBodies()).toEqual([{ parkingSpotCode: 'C3', overrideReason: 'Fuel truck' }]),
    );
  });

  it.each([
    ['the first half of a pair', '\ud83d'],
    ['the second half of a pair', '\ude00'],
    ['NUL', '\0'],
  ])('refuses %s and sends nothing', async (_, character) => {
    const { user } = renderForm('move');

    await user.selectOptions(spot(), 'C3');
    typeReason(`a${character}b`);
    await user.click(button('Move aircraft'));

    expect(reason()).toHaveAccessibleDescription(
      'The reason holds a character that cannot be saved.',
    );
    expect(summary()).toHaveFocus();
    expect(receivedRequests()).toHaveLength(0);
  });

  it('accepts 500 whole pairs', async () => {
    serve(PARKING, confirmed);
    const { user } = renderForm('move');
    const longest = '\u{1F6E9}'.repeat(500);

    await user.selectOptions(spot(), 'C3');
    typeReason(longest);
    await user.click(button('Move aircraft'));

    await waitFor(() =>
      expect(sentBodies()).toEqual([{ parkingSpotCode: 'C3', overrideReason: longest }]),
    );
  });

  it('goes away, and is not sent, for a spot that passes over none', async () => {
    serve(PARKING, confirmed);
    const { user } = renderForm('move');

    await user.selectOptions(spot(), 'C3');
    typeReason('Fuel truck');
    await user.selectOptions(spot(), 'B2');
    expect(noReason()).not.toBeInTheDocument();
    await user.click(button('Move aircraft'));

    await waitFor(() => expect(sentBodies()).toEqual([{ parkingSpotCode: 'B2' }]));
  });

  it('appears when the server asks for one', async () => {
    serve(PARKING, refusal('PARKING_OVERRIDE_REASON_REQUIRED', 'A reason is required.'), confirmed);
    const { user } = renderForm('move');

    await user.selectOptions(spot(), 'B2');
    await user.click(button('Move aircraft'));

    await waitFor(() => expect(reason()).toHaveAccessibleDescription('A reason is required.'));
    expect(spot()).toHaveValue('B2');
    await user.click(button('Move aircraft'));
    expect(receivedRequests()).toHaveLength(1);

    typeReason('Fuel truck');
    await user.click(button('Move aircraft'));
    await waitFor(() =>
      expect(sentBodies()[1]).toEqual({ parkingSpotCode: 'B2', overrideReason: 'Fuel truck' }),
    );
  });
});

describe('refusals', () => {
  it.each([
    ['PARKING_SPOT_OCCUPIED', 409, 'Spot C3 was just taken'],
    ['PARKING_SPOT_OUT_OF_SERVICE', 422, 'Spot C3 is out of service'],
    ['PARKING_AREA_CLOSED', 422, 'The area of spot C3 is closed'],
    ['PARKING_SPOT_NOT_FOUND', 404, 'Spot C3 is no longer listed'],
  ])('clears the spot on %s and keeps the time and the reason', async (code, status, lost) => {
    serve(ARRIVAL, refusal(code, 'Refused.', status, { parkingSpotCode: 'C3' }));
    const { user } = renderForm('arrival');

    fireEvent.change(time(), { target: { value: '2026-08-10T11:40' } });
    await user.selectOptions(spot(), 'C3');
    typeReason('Fuel truck');
    await user.click(button('Park aircraft'));

    await waitFor(() =>
      expect(summary()).toHaveTextContent(`${lost}, so the aircraft was not parked.`),
    );
    expect(summary()).toHaveFocus();
    expect(spot()).toHaveValue('');
    expect(time()).toHaveValue('2026-08-10T11:40');
    expect(reason()).toHaveValue('Fuel truck');
  });

  it('says that a move did not happen', async () => {
    serve(PARKING, refusal('PARKING_SPOT_OCCUPIED', 'Refused.', 409));
    const { user } = renderForm('move');

    await user.selectOptions(spot(), 'B2');
    await user.click(button('Move aircraft'));

    await waitFor(() =>
      expect(summary()).toHaveTextContent('Spot B2 was just taken, so the aircraft was not moved.'),
    );
  });

  it('says that this worker may not pass over the preferred spot, and keeps the values', async () => {
    serve(
      PARKING,
      refusal('CAPABILITY_REQUIRED', 'Not allowed.', 403, { capability: 'DISPATCH_OVERRIDE' }),
    );
    const { user } = renderForm('move');

    await user.selectOptions(spot(), 'C3');
    typeReason('Fuel truck');
    await user.click(button('Move aircraft'));

    await waitFor(() =>
      expect(summary()).toHaveTextContent('You may not pass over preferred spot B2.'),
    );
    expect(spot()).toHaveValue('C3');
    expect(reason()).toHaveValue('Fuel truck');
    expect(button('Move aircraft')).toBeEnabled();
  });

  it('shows a time in the future at the time field', async () => {
    serve(ARRIVAL, refusal('ACTUAL_TIME_IN_FUTURE', 'The time is in the future.'));
    const { user } = renderForm('arrival');

    await user.selectOptions(spot(), 'B2');
    await user.click(button('Park aircraft'));

    await waitFor(() => expect(time()).toHaveAccessibleDescription('The time is in the future.'));
  });

  it('shows a refusal at the field that only its details name', async () => {
    serve(
      PARKING,
      refusal('SPOT_REFUSED', 'The spot does not fit.', 422, { field: 'parkingSpotCode' }),
    );
    const { user } = renderForm('move');

    await user.selectOptions(spot(), 'B2');
    await user.click(button('Move aircraft'));

    await waitFor(() => expect(summary()).toHaveTextContent('The spot does not fit.'));
    expect(picked).toHaveBeenLastCalledWith(
      expect.objectContaining({ error: 'The spot does not fit.' }),
    );
    expect(spot()).toHaveValue('B2');
  });

  it('shows a refused reason above the form while no reason is asked for', async () => {
    serve(
      PARKING,
      refusal('REASON_REFUSED', 'The reason is refused.', 422, { field: 'overrideReason' }),
    );
    const { user } = renderForm('move');

    await user.selectOptions(spot(), 'B2');
    await user.click(button('Move aircraft'));

    await waitFor(() => expect(summary()).toHaveTextContent('The reason is refused.'));
    expect(screen.queryByRole('link', { name: 'The reason is refused.' })).not.toBeInTheDocument();
    expect(noReason()).not.toBeInTheDocument();
  });

  it('shows any other refusal above the form', async () => {
    serve(PARKING, refusal('VISIT_STATE_CONFLICT', 'The visit has changed.', 409));
    const { user } = renderForm('move');

    await user.selectOptions(spot(), 'B2');
    await user.click(button('Move aircraft'));

    await waitFor(() => expect(summary()).toHaveTextContent('The visit has changed.'));
    expect(spot()).toHaveValue('B2');
  });
});

describe('unknown result', () => {
  it('retries the same request after a refresh, without showing the picker', async () => {
    serve(PARKING, () => HttpResponse.error(), confirmed);
    const { user, refresh } = renderForm('move');

    await user.selectOptions(spot(), 'B2');
    await user.click(button('Move aircraft'));
    expect(await screen.findByText(/may or may not have happened/)).toBeInTheDocument();
    expect(screen.queryByLabelText('Parking spot')).not.toBeInTheDocument();

    // The lost request took effect, so the page now reads the aircraft on the chosen spot.
    refresh({ ...onRampVisit, parkingSpotCode: 'B2' });
    expect(screen.queryByLabelText('Parking spot')).not.toBeInTheDocument();
    await user.click(button('Retry'));

    await waitFor(() =>
      expect(screen.queryByText(/may or may not have happened/)).not.toBeInTheDocument(),
    );
    expect(sentBodies()).toEqual([{ parkingSpotCode: 'B2' }, { parkingSpotCode: 'B2' }]);
    const [first, second] = receivedRequests().map(({ headers }) => headers.get('Idempotency-Key'));
    expect(second).toBe(first);
    expect(screen.queryByLabelText('Parking spot')).not.toBeInTheDocument();
  });
});
