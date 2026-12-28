import { QueryClientProvider } from '@tanstack/react-query';
import { act, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';

import { createApiClient, createQueryClient } from '../../api';
import { CapabilitiesProvider, type Capability } from '../../shared';
import { settingsResponse } from '../../shared/testing/airportSettings';
import { findAxeViolations } from '../../shared/testing/axe';
import { stubContractFetch } from '../../shared/testing/contract';
import { renderThemed } from '../../shared/testing/render';
import { AirportSettingsPage } from './index';

const { data: settings, meta } = settingsResponse;
const writer: Capability[] = ['ADMINISTRATION_READ', 'ADMINISTRATION_WRITE'];
const reader: Capability[] = ['ADMINISTRATION_READ'];

const answer = (status: number, body: unknown) =>
  stubContractFetch('/api/v1/airport-settings', 'get', status, body);

const failureBody = (status: number, code: string, retryable: boolean) => ({
  error: { status, code, message: 'No.', ...meta, retryable },
});
const notConfigured = failureBody(404, 'AIRPORT_SETTINGS_NOT_FOUND', false);
const unavailable = failureBody(503, 'DATABASE_UNAVAILABLE', true);

function show(
  fetch: typeof globalThis.fetch,
  capabilities = writer,
  callbacks: { onEdit?: () => void; onSetUp?: () => void } = {},
) {
  const session = { getCsrfToken: () => undefined, onRefused: vi.fn() };
  const cache = createQueryClient();
  // The retry rules have their own tests; here a failure should show at once.
  cache.setDefaultOptions({ queries: { retry: false } });
  const view = renderThemed(
    <QueryClientProvider client={cache}>
      <CapabilitiesProvider capabilities={capabilities}>
        <AirportSettingsPage client={createApiClient({ session, fetch })} {...callbacks} />
      </CapabilitiesProvider>
    </QueryClientProvider>,
  );
  return { ...view, cache };
}

// The value shown beside a label in the description list.
const valueOf = (label: string) => screen.getByText(label, { selector: 'dt' }).nextSibling;

describe('AirportSettingsPage', () => {
  it('shows the settings with the last update in airport time', async () => {
    const updatedAt = '2026-08-10T02:03:27.125Z';
    const { container } = show(
      answer(200, { data: { ...settings, iataCode: 'SYN', updatedAt }, meta }),
    );

    expect(
      await screen.findByRole('heading', { level: 1, name: 'Airport settings' }),
    ).toBeInTheDocument();
    await screen.findByText('KSYN');
    expect(valueOf('ICAO code')).toHaveTextContent('KSYN');
    expect(valueOf('Name')).toHaveTextContent('Synthetic Field');
    expect(valueOf('IATA code')).toHaveTextContent('SYN');
    expect(valueOf('Timezone')).toHaveTextContent('America/New_York');
    expect(valueOf('Last updated')).toHaveTextContent('Aug 9, 2026, 22:03 EDT / 02:03Z (+1 day)');
    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });

  it('says when there is no IATA code', async () => {
    show(answer(200, settingsResponse));

    await screen.findByText('KSYN');

    expect(valueOf('IATA code')).toHaveTextContent('None');
  });

  it('offers Edit to a worker who can write', async () => {
    const onEdit = vi.fn();
    show(answer(200, settingsResponse), writer, { onEdit });

    await userEvent.click(await screen.findByRole('button', { name: 'Edit' }));

    expect(onEdit).toHaveBeenCalledOnce();
  });

  it('shows the settings without any control to a worker who cannot write', async () => {
    show(answer(200, settingsResponse), reader);

    await screen.findByText('KSYN');

    expect(screen.queryByRole('button')).not.toBeInTheDocument();
  });

  it('offers setup to a worker who can write when nothing is configured', async () => {
    const onSetUp = vi.fn();
    show(answer(404, notConfigured), writer, { onSetUp });

    await userEvent.click(await screen.findByRole('button', { name: 'Set up airport' }));

    expect(onSetUp).toHaveBeenCalledOnce();
    expect(screen.getByText('No airport is set up yet.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Edit' })).not.toBeInTheDocument();
  });

  it('offers no setup to a worker who cannot write', async () => {
    show(answer(404, notConfigured), reader);

    expect(await screen.findByText('No airport is set up yet.')).toBeInTheDocument();
    expect(screen.queryByRole('button')).not.toBeInTheDocument();
  });

  it('shows the loading state until the read answers', async () => {
    show(vi.fn(() => new Promise<Response>(() => {})));

    await waitFor(() =>
      expect(screen.getByRole('status')).toHaveTextContent('Loading the airport settings'),
    );
    expect(screen.queryByRole('button')).not.toBeInTheDocument();
  });

  it('shows a failed read as unavailable and reads again on Retry', async () => {
    const fetch = answer(200, settingsResponse);
    fetch.mockImplementationOnce(answer(503, unavailable));
    show(fetch);

    expect(await screen.findByRole('alert')).toHaveTextContent(
      `The airport settings could not be loaded.Request ID: ${meta.requestId}`,
    );
    expect(screen.queryByRole('button', { name: 'Set up airport' })).not.toBeInTheDocument();

    await userEvent.click(screen.getByRole('button', { name: 'Retry' }));

    expect(await screen.findByText('KSYN')).toBeInTheDocument();
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  });

  it('keeps the settings and warns they may be out of date when a re-read fails', async () => {
    const fetch = answer(200, settingsResponse);
    const { cache } = show(fetch);
    await screen.findByText('KSYN');
    expect(screen.queryByRole('status')).not.toBeInTheDocument();

    fetch.mockImplementationOnce(answer(503, unavailable));
    await act(() => cache.refetchQueries());

    await waitFor(() =>
      expect(screen.getByRole('status')).toHaveTextContent(
        /This data may be out of date\. Last updated \d{2}:\d{2} E[SD]T/,
      ),
    );
    expect(valueOf('ICAO code')).toHaveTextContent('KSYN');

    await userEvent.click(screen.getByRole('button', { name: 'Refresh' }));

    await waitFor(() => expect(screen.queryByRole('status')).not.toBeInTheDocument());
    expect(valueOf('ICAO code')).toHaveTextContent('KSYN');
  });
});
