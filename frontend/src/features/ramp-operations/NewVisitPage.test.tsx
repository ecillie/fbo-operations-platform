import { QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { HttpResponse } from 'msw';
import { createMemoryRouter, Link, RouterProvider } from 'react-router';
import { describe, expect, it, vi } from 'vitest';

import { createApiClient, createQueryClient } from '../../api';
import { AppTheme } from '../../shared';
import { findAxeViolations } from '../../shared/testing/axe';
import { offContractHandler, receivedRequests, server } from '../../shared/testing/server';
import { onRampVisit } from '../../shared/testing/visits';
import { NewVisitPage } from './NewVisitPage';

const meta = { requestId: '0198a6c1-2f31-7b0e-8a44-0242ac120002' };
const session = { getCsrfToken: () => 'a'.repeat(64), onRefused: vi.fn() };

const confirmed = () => HttpResponse.json({ data: onRampVisit, meta }, { status: 201 });

function refusal(code: string, message: string, status: number, details?: object) {
  return () =>
    HttpResponse.json({ error: { code, message, ...meta, retryable: false, details } }, { status });
}

/** Answers in turn; the last answer also serves every later request. */
function serve(...answers: (() => Response)[]) {
  server.use(
    offContractHandler('/api/v1/aircraft-visits', 'post', () =>
      (answers.length > 1 ? answers.shift()! : answers[0])(),
    ),
  );
}

const sentBodies = () => receivedRequests().map(({ body }) => JSON.parse(body) as unknown);

function renderPage() {
  const client = createApiClient({ session });
  const router = createMemoryRouter(
    [
      {
        path: '/visits/new',
        element: (
          <>
            <Link to="/elsewhere">Elsewhere</Link>
            <NewVisitPage client={client} timeZone="America/New_York" />
          </>
        ),
      },
      { path: '/visits/:visitId', element: <p>The visit page</p> },
      { path: '/elsewhere', element: <p>Another page</p> },
    ],
    { initialEntries: ['/visits/new'] },
  );
  const user = userEvent.setup();
  render(
    <AppTheme>
      <QueryClientProvider client={createQueryClient()}>
        <main>
          <RouterProvider router={router} />
        </main>
      </QueryClientProvider>
    </AppTheme>,
  );
  return { user, router };
}

const tail = () => screen.getByRole<HTMLInputElement>('textbox', { name: /^Tail number/ });
const arrival = () => screen.getByLabelText<HTMLInputElement>(/^Estimated arrival \(/);
const departure = () => screen.getByLabelText<HTMLInputElement>(/^Estimated departure \(/);
const notes = () => screen.getByRole<HTMLTextAreaElement>('textbox', { name: 'Notes' });
const button = (name: string) => screen.getByRole('button', { name });
const type = (field: HTMLElement, value: string) => fireEvent.change(field, { target: { value } });

function fill() {
  type(tail(), ' n172sp ');
  type(arrival(), '2026-08-09T10:00');
  type(departure(), '2026-08-10T12:00');
}

const body = {
  tailNumber: 'N172SP',
  estimatedArrivalAt: '2026-08-09T14:00:00Z',
  estimatedDepartureAt: '2026-08-10T16:00:00Z',
  notes: null,
};

describe('NewVisitPage', () => {
  it('asks for every required value and sends nothing without them', async () => {
    const { user } = renderPage();
    expect(await findAxeViolations(screen.getByRole('main'))).toEqual([]);

    await user.click(button('Create visit'));

    expect(screen.getByRole('alert')).toHaveFocus();
    expect(tail()).toHaveAccessibleDescription('Enter the tail number.');
    expect(arrival()).toHaveAccessibleDescription('Estimated arrival: Enter a date and time.');
    expect(departure()).toHaveAccessibleDescription('Estimated departure: Enter a date and time.');
    expect(receivedRequests()).toHaveLength(0);
    expect(await findAxeViolations(screen.getByRole('main'))).toEqual([]);
  });

  it('refuses a departure that is not after the arrival', async () => {
    const { user } = renderPage();

    fill();
    type(departure(), '2026-08-09T10:00');
    await user.click(button('Create visit'));

    expect(departure()).toHaveAccessibleDescription(/must be after the estimated arrival/);
    expect(receivedRequests()).toHaveLength(0);
  });

  it.each([
    ['the first half of a pair', '\ud83d'],
    ['the second half of a pair', '\ude00'],
    ['NUL', '\0'],
  ])('refuses %s in the notes and sends nothing', async (_, character) => {
    const { user } = renderPage();

    fill();
    type(notes(), `a${character}b`);
    await user.click(button('Create visit'));

    expect(notes()).toHaveAccessibleDescription(
      /The notes hold a character that cannot be saved\./,
    );
    expect(notes()).toBeInvalid();
    expect(screen.getByRole('alert')).toHaveFocus();
    expect(receivedRequests()).toHaveLength(0);
  });

  it('accepts a whole pair in the notes', async () => {
    serve(confirmed);
    const { user } = renderPage();

    fill();
    type(notes(), 'Fuel \u{1f600}');
    await user.click(button('Create visit'));

    expect(await screen.findByText('The visit page')).toBeInTheDocument();
    expect(sentBodies()).toEqual([{ ...body, notes: 'Fuel \u{1f600}' }]);
  });

  it('opens the new visit once the server has confirmed it, without a warning', async () => {
    serve(confirmed);
    const { user, router } = renderPage();

    fill();
    type(notes(), '  Fuel on arrival ');
    await user.click(button('Create visit'));

    expect(await screen.findByText('The visit page')).toBeInTheDocument();
    expect(router.state.location.pathname).toBe('/visits/1842');
    expect(sentBodies()).toEqual([{ ...body, notes: 'Fuel on arrival' }]);
  });

  it.each([
    ['AIRCRAFT_NOT_FOUND', 404, 'No aircraft has the tail number N172SP.'],
    ['AIRCRAFT_INACTIVE', 422, 'Aircraft N172SP is inactive, so it cannot have a new visit.'],
    ['AIRCRAFT_ALREADY_ACTIVE', 409, 'Aircraft N172SP already has an active visit.'],
  ])('shows %s at the tail number and keeps what was typed', async (code, status, message) => {
    serve(refusal(code, 'Refused.', status));
    const { user } = renderPage();

    fill();
    type(notes(), 'Fuel');
    await user.click(button('Create visit'));

    await waitFor(() => expect(tail()).toHaveAccessibleDescription(message));
    expect(screen.getByRole('alert')).toHaveFocus();
    expect(tail()).toHaveValue(' n172sp ');
    expect(arrival()).toHaveValue('2026-08-09T10:00');
    expect(departure()).toHaveValue('2026-08-10T12:00');
    expect(notes()).toHaveValue('Fuel');
    const link = screen.queryByRole('link', { name: /active visit of N172SP/ });
    if (code === 'AIRCRAFT_ALREADY_ACTIVE') {
      expect(link).toHaveAttribute('href', '/visits?tailNumber=N172SP');
    } else {
      expect(link).not.toBeInTheDocument();
    }
    expect(await findAxeViolations(screen.getByRole('main'))).toEqual([]);
  });

  it('shows a refused time order at the departure', async () => {
    serve(refusal('VISIT_TIME_ORDER_INVALID', 'Refused.', 422));
    const { user } = renderPage();

    fill();
    await user.click(button('Create visit'));

    await waitFor(() =>
      expect(departure()).toHaveAccessibleDescription(/must be after the estimated arrival/),
    );
  });

  it('shows a refusal at the field that only its details name', async () => {
    serve(refusal('NOTES_REFUSED', 'The notes cannot be saved.', 422, { field: 'notes' }));
    const { user } = renderPage();

    fill();
    await user.click(button('Create visit'));

    await waitFor(() => expect(notes()).toHaveAccessibleDescription(/The notes cannot be saved\./));
    expect(notes()).toBeInvalid();
    expect(tail()).toBeValid();
  });

  it('shows any other refusal above the form', async () => {
    serve(refusal('CONCURRENT_MODIFICATION', 'Try again.', 409));
    const { user } = renderPage();

    fill();
    await user.click(button('Create visit'));

    expect(await screen.findByRole('alert')).toHaveTextContent('Try again.');
    expect(tail()).toBeValid();
    expect(tail()).toHaveValue(' n172sp ');
  });

  it('offers Retry and Discard after a lost answer, and opens no visit', async () => {
    serve(() => HttpResponse.error());
    const { user, router } = renderPage();

    fill();
    await user.click(button('Create visit'));

    expect(await screen.findByText(/may or may not have happened/)).toBeInTheDocument();
    expect(button('Retry')).toBeEnabled();
    expect(button('Create visit')).toBeDisabled();
    expect(router.state.location.pathname).toBe('/visits/new');
    expect(await findAxeViolations(screen.getByRole('main'))).toEqual([]);

    await user.click(button('Discard'));

    const notice = screen.getByRole('alert');
    expect(notice).toHaveTextContent('The visit may have been created.');
    expect(notice).toHaveFocus();
    expect(screen.getByRole('link', { name: 'active visits' })).toHaveAttribute(
      'href',
      '/visits?tailNumber=N172SP',
    );
    expect(button('Create visit')).toBeEnabled();
    expect(receivedRequests()).toHaveLength(1);
  });

  it('opens the visit when a retry is confirmed', async () => {
    serve(() => HttpResponse.error(), confirmed);
    const { user } = renderPage();

    fill();
    await user.click(button('Create visit'));
    await user.click(await screen.findByRole('button', { name: 'Retry' }));

    expect(await screen.findByText('The visit page')).toBeInTheDocument();
    expect(sentBodies()).toEqual([body, body]);
  });

  it('warns before what was typed is left behind', async () => {
    const { user } = renderPage();

    type(tail(), 'N1');
    await user.click(screen.getByRole('link', { name: 'Elsewhere' }));
    expect(screen.getByRole('dialog', { name: 'Leave this page?' })).toBeInTheDocument();

    await user.click(button('Leave'));
    expect(await screen.findByText('Another page')).toBeInTheDocument();
  });
});
