import { QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { HttpResponse } from 'msw';
import type { ReactNode } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { createApiClient, createQueryClient, type Schemas } from '../../api';
import { AppTheme } from '../../shared';
import { findAxeViolations } from '../../shared/testing/axe';
import { offContractHandler, receivedRequests, server } from '../../shared/testing/server';
import { onRampVisit } from '../../shared/testing/visits';
import { CancelVisitForm, DepartureForm } from './EndVisitForms';
import { cancelVisitMutation, recordVisitDepartureMutation } from './mutations';
import { useVisitAction } from './useVisitAction';

const meta = { requestId: '0198a6c1-2f31-7b0e-8a44-0242ac120002' };
const session = { getCsrfToken: () => 'a'.repeat(64), onRefused: vi.fn() };
const DEPARTURE = '/api/v1/aircraft-visits/{visitId}/departure';
const CANCELLATION = '/api/v1/aircraft-visits/{visitId}/cancellation';

const confirmed = () => HttpResponse.json({ data: { ...onRampVisit, status: 'DEPARTED' }, meta });

function refusal(
  code: string,
  message: string,
  status = 422,
  fields: { fieldErrors?: object[]; details?: object } = {},
) {
  return () =>
    HttpResponse.json(
      { error: { code, message, ...meta, retryable: false, ...fields } },
      { status },
    );
}

/** Answers in turn; the last answer also serves every later request. */
function serve(path: string, ...answers: (() => Response)[]) {
  server.use(
    offContractHandler(path, 'post', () => (answers.length > 1 ? answers.shift()! : answers[0])()),
  );
}

const sentBodies = () => receivedRequests().map(({ body }) => JSON.parse(body) as unknown);

function renderForm(content: () => ReactNode) {
  const cache = createQueryClient();
  const user = userEvent.setup();
  render(
    <AppTheme>
      <QueryClientProvider client={cache}>{content()}</QueryClientProvider>
    </AppTheme>,
  );
  return { user };
}

function renderDeparture(visit: Schemas['AircraftVisit'] = onRampVisit) {
  const client = createApiClient({ session });
  const cache = createQueryClient();
  const options = recordVisitDepartureMutation(client, cache);
  function Page() {
    const action = useVisitAction(options, visit, ({ status }) => status === 'DEPARTED');
    return (
      <DepartureForm visit={visit} timeZone="America/New_York" action={action} onClose={() => {}} />
    );
  }
  return renderForm(() => <Page />);
}

function renderCancellation() {
  const options = cancelVisitMutation(createApiClient({ session }), createQueryClient());
  function Page() {
    const action = useVisitAction(options, onRampVisit, ({ status }) => status === 'CANCELLED');
    return <CancelVisitForm visit={onRampVisit} action={action} onClose={() => {}} />;
  }
  return renderForm(() => <Page />);
}

const time = () => screen.getByLabelText<HTMLInputElement>(/^Departure time \(America\/New_York\)/);
const type = (local: string) => fireEvent.change(time(), { target: { value: local } });
const reason = () => screen.getByLabelText<HTMLTextAreaElement>('Reason');
const button = (name: string) => screen.getByRole('button', { name });
const summary = () => screen.getByRole('alert');

afterEach(() => {
  vi.useRealTimers();
});

describe('departure form', () => {
  it('says the step cannot be undone, with the current airport time filled in', async () => {
    vi.useFakeTimers({ toFake: ['Date'], now: new Date('2026-08-10T15:52:30Z') });
    renderDeparture();

    expect(screen.getByText(/This cannot be undone/)).toBeInTheDocument();
    expect(button('Record departure')).toBeEnabled();
    expect(time()).toHaveValue('2026-08-10T11:52');
    expect(await findAxeViolations(screen.getByRole('dialog'))).toEqual([]);
  });

  it('refuses a time before the arrival at the field, and sends one equal to it', async () => {
    serve(DEPARTURE, confirmed);
    const { user } = renderDeparture({
      ...onRampVisit,
      actualArrivalAt: '2026-08-09T14:07:00Z',
    });

    type('2026-08-09T10:06');
    await user.click(button('Record departure'));
    expect(time()).toHaveAccessibleDescription(/cannot be before the arrival/);
    expect(time()).toBeInvalid();
    expect(summary()).toHaveFocus();
    expect(receivedRequests()).toHaveLength(0);
    expect(await findAxeViolations(screen.getByRole('dialog'))).toEqual([]);

    type('2026-08-09T10:07');
    await user.click(button('Record departure'));
    await waitFor(() => expect(button('Record departure')).toBeDisabled());
    expect(sentBodies()).toEqual([{ actualDepartureAt: '2026-08-09T14:07:00Z' }]);
  });

  it('asks for a time when the field is empty', async () => {
    const { user } = renderDeparture();

    type('');
    await user.click(button('Record departure'));

    expect(time()).toHaveAccessibleDescription('Enter the departure time.');
    expect(receivedRequests()).toHaveLength(0);
  });

  it.each([
    ['VISIT_TIME_ORDER_INVALID', 'The departure time cannot precede the arrival time.'],
    ['ACTUAL_TIME_IN_FUTURE', 'An actual time cannot be more than five minutes in the future.'],
  ])('shows %s at the field and keeps what was typed', async (code, message) => {
    serve(DEPARTURE, refusal(code, message));
    const { user } = renderDeparture();

    type('2026-08-10T11:00');
    await user.click(button('Record departure'));

    await waitFor(() => expect(time()).toHaveAccessibleDescription(message));
    expect(summary()).toHaveFocus();
    expect(time()).toHaveValue('2026-08-10T11:00');
    expect(button('Record departure')).toBeEnabled();
  });

  it('shows a refusal at the field that only its details name', async () => {
    const message = 'The departure time cannot be saved.';
    const details = { field: 'actualDepartureAt' };
    serve(DEPARTURE, refusal('DEPARTURE_REFUSED', message, 422, { details }));
    const { user } = renderDeparture();

    await user.click(button('Record departure'));

    await waitFor(() => expect(time()).toHaveAccessibleDescription(message));
    expect(time()).toBeInvalid();
  });

  it('shows any other refusal without blaming the field', async () => {
    serve(DEPARTURE, refusal('VISIT_STATE_CONFLICT', 'The visit has changed.', 409));
    const { user } = renderDeparture();

    await user.click(button('Record departure'));

    expect(await screen.findByRole('alert')).toHaveTextContent('The visit has changed.');
    expect(time()).toBeValid();
  });

  it('keeps an unknown result, and says why a retry did not get through', async () => {
    serve(
      DEPARTURE,
      () => HttpResponse.error(),
      refusal('ACCESS_DENIED', 'You may not do this.', 403),
      confirmed,
    );
    const { user } = renderDeparture();

    await user.click(button('Record departure'));
    expect(await screen.findByText(/may or may not have happened/)).toBeInTheDocument();
    expect(button('Record departure')).toBeDisabled();

    await user.click(button('Retry'));
    expect(await screen.findByText(/You may not do this\./)).toBeInTheDocument();
    expect(screen.queryByText('There is a problem')).not.toBeInTheDocument();
    expect(screen.getByText(/may or may not have happened/)).toBeInTheDocument();

    await user.click(button('Discard'));
    expect(button('Record departure')).toBeEnabled();
  });
});

describe('cancel visit form', () => {
  it('says the step cannot be undone, and sends no reason when none was typed', async () => {
    serve(CANCELLATION, confirmed);
    const { user } = renderCancellation();

    expect(screen.getByText(/This cannot be undone/)).toBeInTheDocument();
    expect(await findAxeViolations(screen.getByRole('dialog'))).toEqual([]);

    await user.type(reason(), '   ');
    await user.click(button('Cancel visit'));

    await waitFor(() => expect(button('Cancel visit')).toBeDisabled());
    expect(sentBodies()).toEqual([{}]);
  });

  it('sends the reason that was typed', async () => {
    serve(CANCELLATION, confirmed);
    const { user } = renderCancellation();

    await user.type(reason(), 'Weather');
    await user.click(button('Cancel visit'));

    await waitFor(() => expect(sentBodies()).toEqual([{ reason: 'Weather' }]));
  });

  it.each([
    ['the first half of a pair', '\ud83d'],
    ['the second half of a pair', '\ude00'],
    ['NUL', '\0'],
  ])('refuses %s in the reason and sends nothing', async (_, character) => {
    const { user } = renderCancellation();

    fireEvent.change(reason(), { target: { value: `a${character}b` } });
    await user.click(button('Cancel visit'));

    expect(reason()).toHaveAccessibleDescription(
      'The reason holds a character that cannot be saved.',
    );
    expect(summary()).toHaveFocus();
    expect(receivedRequests()).toHaveLength(0);
  });

  // The characters are whole surrogate pairs, which the reason may hold.
  it('refuses more than 500 characters, counting each code point once', async () => {
    serve(CANCELLATION, confirmed);
    const { user } = renderCancellation();

    fireEvent.change(reason(), { target: { value: '\u{1F6E9}'.repeat(501) } });
    await user.click(button('Cancel visit'));
    expect(reason()).toHaveAccessibleDescription('The reason must be 500 characters or fewer.');
    expect(receivedRequests()).toHaveLength(0);

    fireEvent.change(reason(), { target: { value: '\u{1F6E9}'.repeat(500) } });
    await user.click(button('Cancel visit'));
    await waitFor(() => expect(receivedRequests()).toHaveLength(1));
  });

  it('shows what the server said about the reason and keeps it', async () => {
    serve(
      CANCELLATION,
      refusal('REQUEST_VALIDATION_FAILED', 'The request is invalid.', 400, {
        fieldErrors: [
          { field: 'reason', code: 'INVALID_FORMAT', message: 'The reason cannot be saved.' },
        ],
      }),
    );
    const { user } = renderCancellation();

    await user.type(reason(), 'Weather');
    await user.click(button('Cancel visit'));

    await waitFor(() =>
      expect(reason()).toHaveAccessibleDescription('The reason cannot be saved.'),
    );
    expect(reason()).toHaveValue('Weather');
  });
});
