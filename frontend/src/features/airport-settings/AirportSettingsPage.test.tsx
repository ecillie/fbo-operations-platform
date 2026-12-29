import { QueryClientProvider } from '@tanstack/react-query';
import { act, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';

import { createApiClient, createQueryClient } from '../../api';
import { AppTheme, CapabilitiesProvider, type Capability } from '../../shared';
import { saveRequest, settingsResponse } from '../../shared/testing/airportSettings';
import { findAxeViolations } from '../../shared/testing/axe';
import { contractResponse, type Method } from '../../shared/testing/contract';
import { renderThemed } from '../../shared/testing/render';
import {
  contractHandler,
  type OffContractAnswer,
  offContractHandler,
  receivedRequests,
  server,
} from '../../shared/testing/server';
import { AirportSettingsPage } from './index';

const { data: settings, meta } = settingsResponse;
const writer: Capability[] = ['ADMINISTRATION_READ', 'ADMINISTRATION_WRITE'];
const reader: Capability[] = ['ADMINISTRATION_READ'];

const path = '/api/v1/airport-settings';
const answerRead = (status: number, body: unknown) =>
  server.use(contractHandler(path, 'get', status, body));

const failureBody = (status: number, code: string, retryable: boolean, extra = {}) => ({
  error: { status, code, message: 'No.', ...meta, retryable, ...extra },
});
const notConfigured = failureBody(404, 'AIRPORT_SETTINGS_NOT_FOUND', false);
const unavailable = failureBody(503, 'DATABASE_UNAVAILABLE', true);

function show(capabilities = writer) {
  const session = { getCsrfToken: () => 'a'.repeat(64), onRefused: vi.fn() };
  const cache = createQueryClient();
  // The retry rules have their own tests; here a failure should show at once.
  cache.setDefaultOptions({ queries: { retry: false } });
  const client = createApiClient({ session });
  const page = (held: Capability[]) => (
    <QueryClientProvider client={cache}>
      <CapabilitiesProvider capabilities={held}>
        <AirportSettingsPage client={client} />
      </CapabilitiesProvider>
    </QueryClientProvider>
  );
  const view = renderThemed(page(capabilities));
  const change = (held: Capability[]) =>
    view.rerender(
      <AppTheme>
        <main>{page(held)}</main>
      </AppTheme>,
    );
  return { ...view, cache, change, user: userEvent.setup() };
}

/** An API that keeps what is saved, or refuses every save when `refusal` is given. */
function fakeApi(initial?: typeof settings, refusal?: ReturnType<typeof failureBody>) {
  let stored = initial;
  // Takes over the next request only, whichever method it has.
  let override: ((normal: () => ReturnType<OffContractAnswer>) => Promise<Response>) | undefined;

  const read = () =>
    stored
      ? contractResponse(path, 'get', 200, { data: stored, meta })()
      : contractResponse(path, 'get', 404, notConfigured)();
  const save = async (request: Request) => {
    if (refusal) {
      return contractResponse(path, 'put', refusal.error.status, refusal)();
    }
    const { icaoCode, name, iataCode, timezone } = (await request.clone().json()) as Omit<
      typeof saveRequest,
      'iataCode'
    > & { iataCode: string | null };
    stored = { ...settings, ...stored, icaoCode, name, iataCode, timezone } as typeof settings;
    return contractResponse(path, 'put', 200, { data: stored, meta })();
  };
  // The answer depends on what is stored when it is given; contractResponse still checks it.
  const answering = (method: Method, normal: OffContractAnswer) =>
    offContractHandler(path, method, (request) => {
      const taken = override;
      override = undefined;
      return taken ? taken(() => normal(request)) : normal(request);
    });
  server.use(answering('get', read), answering('put', save));

  return {
    change(values: Partial<typeof settings>) {
      stored = { ...settings, ...stored, ...values };
    },
    failNextRead() {
      override = () => Promise.resolve(contractResponse(path, 'get', 503, unavailable)());
    },
    neverAnswerNext() {
      override = () => new Promise<Response>(() => {});
    },
    // Holds the next request until the returned function releases it and lets the page settle.
    holdNext(cache: ReturnType<typeof createQueryClient>) {
      let release: () => void = () => {};
      const held = new Promise<void>((resolve) => {
        release = resolve;
      });
      override = async (normal) => {
        await held;
        return normal();
      };
      return async () => {
        release();
        // The answer takes more than one turn to arrive, so wait for the cache to have it.
        await waitFor(() => expect(cache.isFetching() + cache.isMutating()).toBe(0));
        await act(() => new Promise<void>((resolve) => setTimeout(resolve)));
      };
    },
  };
}

const sent = () => receivedRequests().filter(({ method }) => method === 'PUT');

const nameInput = () => screen.getByRole('textbox', { name: /^Name/ });
const button = (name: string) => screen.getByRole('button', { name });
type User = ReturnType<typeof userEvent.setup>;

async function openEdit(user: User) {
  await user.click(await screen.findByRole('button', { name: 'Edit' }));
  await screen.findByRole('textbox', { name: /^Name/ });
}

async function typeInto(user: User, input: HTMLElement, value: string) {
  await user.clear(input);
  await user.click(input);
  await user.paste(value);
}

const reason = () => screen.getByRole('textbox', { name: /Reason for the change/ });

async function saveName(user: User, name: string) {
  await typeInto(user, nameInput(), name);
  await typeInto(user, reason(), 'Renamed.');
  await user.click(button('Save'));
}

// The value shown beside a label in the description list.
const valueOf = (label: string) => screen.getByText(label, { selector: 'dt' }).nextSibling;

describe('AirportSettingsPage', () => {
  it('shows the settings with the last update in airport time', async () => {
    const updatedAt = '2026-08-10T02:03:27.125Z';
    answerRead(200, { data: { ...settings, iataCode: 'SYN', updatedAt }, meta });
    const { container } = show();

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
    answerRead(200, settingsResponse);
    show();

    await screen.findByText('KSYN');

    expect(valueOf('IATA code')).toHaveTextContent('None');
  });

  it('shows the settings without any control to a worker who cannot write', async () => {
    answerRead(200, settingsResponse);
    show(reader);

    await screen.findByText('KSYN');

    expect(screen.queryByRole('button')).not.toBeInTheDocument();
  });

  it('offers no setup to a worker who cannot write', async () => {
    answerRead(404, notConfigured);
    show(reader);

    expect(await screen.findByText('No airport is set up yet.')).toBeInTheDocument();
    expect(screen.queryByRole('button')).not.toBeInTheDocument();
  });

  it('shows the loading state until the read answers', async () => {
    server.use(offContractHandler(path, 'get', () => new Promise<Response>(() => {})));
    show();

    await waitFor(() =>
      expect(screen.getByRole('status')).toHaveTextContent('Loading the airport settings'),
    );
    expect(screen.queryByRole('button')).not.toBeInTheDocument();
  });

  it('shows a failed read as unavailable and reads again on Retry', async () => {
    fakeApi(settings).failNextRead();
    show();

    expect(await screen.findByRole('alert')).toHaveTextContent(
      `The airport settings could not be loaded.Request ID: ${meta.requestId}`,
    );
    expect(screen.queryByRole('button', { name: 'Set up airport' })).not.toBeInTheDocument();

    await userEvent.click(screen.getByRole('button', { name: 'Retry' }));

    expect(await screen.findByText('KSYN')).toBeInTheDocument();
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  });

  it('keeps the settings and warns they may be out of date when a re-read fails', async () => {
    const api = fakeApi(settings);
    const { cache } = show();
    await screen.findByText('KSYN');
    expect(screen.queryByRole('status')).not.toBeInTheDocument();

    api.failNextRead();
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

  it('sets up the airport and shows the saved values as Saved', async () => {
    fakeApi();
    const { user, unmount } = show();

    await user.click(await screen.findByRole('button', { name: 'Set up airport' }));
    expect(screen.queryByRole('button', { name: 'Edit' })).not.toBeInTheDocument();
    await typeInto(user, screen.getByRole('textbox', { name: /ICAO code/ }), 'KSYN');
    await typeInto(user, nameInput(), 'Synthetic Field');
    await typeInto(user, screen.getByRole('combobox', { name: /Timezone/ }), 'New_Yo');
    await user.click(screen.getByRole('option', { name: 'America/New_York' }));
    await typeInto(user, reason(), saveRequest.reason);
    await user.click(button('Save'));

    await waitFor(() => expect(screen.getByRole('status')).toHaveTextContent('Saved'));
    expect(valueOf('Name')).toHaveTextContent('Synthetic Field');
    expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
    expect(JSON.parse(sent()[0].body)).toEqual(saveRequest);

    unmount();
    show();
    expect(await screen.findByText('KSYN')).toBeInTheDocument();
    expect(valueOf('Name')).toHaveTextContent('Synthetic Field');
    expect(screen.queryByRole('status')).not.toBeInTheDocument();
  });

  it('saves an edit, and clears Saved when the form is opened again', async () => {
    fakeApi(settings);
    const { user, unmount } = show();

    await openEdit(user);
    await saveName(user, 'Renamed Field');

    await waitFor(() => expect(screen.getByRole('status')).toHaveTextContent('Saved'));
    expect(valueOf('Name')).toHaveTextContent('Renamed Field');
    await openEdit(user);
    expect(nameInput()).toHaveValue('Renamed Field');
    await user.click(button('Cancel'));
    expect(screen.queryByRole('status')).not.toBeInTheDocument();

    unmount();
    show();
    expect(await screen.findByText('Renamed Field')).toBeInTheDocument();
  });

  it('reads the latest values before Edit opens the form', async () => {
    const api = fakeApi(settings);
    const { user } = show();
    await screen.findByText('KSYN');
    api.change({ name: 'Changed Elsewhere' });

    await openEdit(user);

    expect(nameInput()).toHaveValue('Changed Elsewhere');
  });

  it('keeps the read view and warns when the read for Edit fails', async () => {
    const api = fakeApi(settings);
    const { user } = show();
    await screen.findByText('KSYN');
    api.failNextRead();

    await user.click(button('Edit'));

    await waitFor(() =>
      expect(screen.getByRole('status')).toHaveTextContent('This data may be out of date.'),
    );
    expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
    expect(button('Edit')).toBeEnabled();
  });

  it('keeps typed values through a background refresh', async () => {
    const api = fakeApi(settings);
    const { user, cache } = show();
    await openEdit(user);
    await typeInto(user, nameInput(), 'Typed Field');
    api.change({ name: 'Changed Elsewhere' });

    await act(() => cache.refetchQueries());

    expect(nameInput()).toHaveValue('Typed Field');
  });

  it('keeps a first setup through a background refresh', async () => {
    const api = fakeApi();
    const { user, cache } = show();
    await user.click(await screen.findByRole('button', { name: 'Set up airport' }));
    await user.type(nameInput(), 'Typed Field');
    api.neverAnswerNext();

    // With nothing read yet, TanStack Query goes back to pending while it reads again.
    act(() => void cache.refetchQueries());

    await waitFor(() => expect(cache.isFetching()).toBe(1));
    expect(nameInput()).toHaveValue('Typed Field');
  });

  it('discards typed values on Cancel and when the page is left', async () => {
    fakeApi(settings);
    const { user, unmount } = show();
    await openEdit(user);
    await typeInto(user, nameInput(), 'Typed Field');

    await user.click(button('Cancel'));

    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    expect(valueOf('Name')).toHaveTextContent('Synthetic Field');
    await openEdit(user);
    expect(nameInput()).toHaveValue('Synthetic Field');

    await typeInto(user, nameInput(), 'Typed Field');
    unmount();
    const again = show();
    await openEdit(again.user);
    expect(nameInput()).toHaveValue('Synthetic Field');
    expect(sent()).toHaveLength(0);
  });

  it.each([
    [
      'a validation refusal',
      failureBody(400, 'REQUEST_VALIDATION_FAILED', false, {
        fieldErrors: [{ field: 'name', code: 'SIZE', message: 'That name is too long.' }],
      }),
      'That name is too long.',
    ],
    [
      'a rule refusal',
      failureBody(422, 'AIRPORT_SETTINGS_INVALID', false, { details: { field: 'name' } }),
      'No.',
    ],
  ])('marks the named field and focuses the summary for %s', async (_, refusal, message) => {
    fakeApi(settings, refusal);
    const { user } = show();
    await openEdit(user);

    await saveName(user, 'Typed Field');

    const summary = await screen.findByRole('alert', { name: 'There is a problem' });
    await waitFor(() => expect(summary).toHaveFocus());
    expect(within(summary).getByRole('link', { name: message })).toBeInTheDocument();
    expect(nameInput()).toHaveAccessibleDescription(message);
    expect(nameInput()).toHaveValue('Typed Field');
    expect(screen.queryByRole('status')).not.toBeInTheDocument();
  });

  it('shows a refusal that names no field with its message', async () => {
    fakeApi(settings, failureBody(403, 'ACCESS_DENIED', false));
    const { user } = show();
    await openEdit(user);

    await saveName(user, 'Typed Field');

    const summary = await screen.findByRole('alert', { name: 'There is a problem' });
    await waitFor(() => expect(summary).toHaveFocus());
    expect(summary).toHaveTextContent('No.');
    expect(within(summary).queryByRole('link')).not.toBeInTheDocument();
    expect(nameInput()).toHaveValue('Typed Field');

    // Each new answer takes focus back, not only the first.
    await user.click(button('Save'));
    await waitFor(() => expect(sent()).toHaveLength(2));
    await waitFor(() =>
      expect(screen.getByRole('alert', { name: 'There is a problem' })).toHaveFocus(),
    );
  });

  it.each(['CONCURRENT_MODIFICATION', 'ADMINISTRATION_CONFLICT'])(
    'shows the conflict state for %s, and Reload shows the latest values',
    async (code) => {
      const api = fakeApi(settings, failureBody(409, code, false));
      const { user } = show();
      await openEdit(user);

      await saveName(user, 'Typed Field');

      await waitFor(() =>
        expect(screen.getByRole('status')).toHaveTextContent('Your change was not saved'),
      );
      expect(screen.queryByRole('alert')).not.toBeInTheDocument();
      expect(nameInput()).toHaveValue('Typed Field');
      api.change({ name: 'Changed Elsewhere' });

      await user.click(button('Reload'));

      expect(await screen.findByText('Changed Elsewhere')).toBeInTheDocument();
      expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
      expect(screen.queryByRole('status')).not.toBeInTheDocument();
      expect(sent()).toHaveLength(1);
    },
  );

  it('reloads to the existing airport when a first setup finds one configured', async () => {
    const api = fakeApi(undefined, failureBody(409, 'AIRPORT_ALREADY_CONFIGURED', false));
    const { user } = show();
    await user.click(await screen.findByRole('button', { name: 'Set up airport' }));
    await user.type(screen.getByRole('textbox', { name: /ICAO code/ }), 'KOTH');
    await user.type(screen.getByRole('combobox', { name: /Timezone/ }), 'New_Yo');
    await user.click(screen.getByRole('option', { name: 'America/New_York' }));
    await saveName(user, 'Typed Field');
    await screen.findByRole('button', { name: 'Reload' });
    api.change({});

    await user.click(button('Reload'));

    expect(await screen.findByText('KSYN')).toBeInTheDocument();
    expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
  });

  it('keeps the form and says the outcome is unknown when a save gets no clear answer', async () => {
    fakeApi(settings, unavailable);
    const { user } = show();
    await openEdit(user);

    await saveName(user, 'Typed Field');

    await waitFor(() =>
      expect(screen.getByRole('status')).toHaveTextContent(
        'The change may or may not have happened.',
      ),
    );
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Retry' })).not.toBeInTheDocument();
    expect(nameInput()).toHaveValue('Typed Field');
    expect(reason()).toHaveValue('Renamed.');
    expect(screen.queryByText('Saved')).not.toBeInTheDocument();
    expect(sent()).toHaveLength(1);
  });

  it.each([
    ['refused', failureBody(403, 'ACCESS_DENIED', false), 'alert', 'No.'],
    ['uncertain', unavailable, 'status', 'The change may or may not have happened.'],
  ] as const)(
    'offers no Cancel while a save is in flight, and shows that it was %s',
    async (_, refusal, role, message) => {
      const api = fakeApi(settings, refusal);
      const { user, cache } = show();
      await openEdit(user);
      const release = api.holdNext(cache);

      await saveName(user, 'Sent Field');

      expect(button('Cancel')).toBeDisabled();
      await release();
      await waitFor(() => expect(screen.getByRole(role)).toHaveTextContent(message));
      expect(button('Cancel')).toBeEnabled();
    },
  );

  it('does not let a save from a withdrawn form close a newer one', async () => {
    const api = fakeApi(settings);
    const { user, change, cache } = show();
    await openEdit(user);
    const release = api.holdNext(cache);
    await saveName(user, 'Sent Field');

    change(reader);
    change(writer);
    await openEdit(user);
    await typeInto(user, nameInput(), 'Typed Field');
    await release();

    expect(nameInput()).toHaveValue('Typed Field');
  });

  it('never opens the form when the write capability is withdrawn during the Edit read', async () => {
    const api = fakeApi(settings);
    const { user, change, cache } = show();
    await screen.findByText('KSYN');
    const release = api.holdNext(cache);
    await user.click(button('Edit'));

    change(reader);
    await release();

    expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
    change(writer);
    expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
    expect(button('Edit')).toBeEnabled();
  });

  it('keeps keyboard focus in the page as the form opens and closes', async () => {
    fakeApi();
    const { user } = show();
    const heading = () => screen.getByRole('heading', { level: 1 });
    const press = async (name: string) => {
      (await screen.findByRole('button', { name })).focus();
      await user.keyboard('{Enter}');
    };

    await press('Set up airport');
    expect(screen.getByRole('textbox', { name: /ICAO code/ })).toHaveFocus();

    await press('Cancel');
    expect(heading()).toHaveFocus();

    await press('Set up airport');
    await typeInto(user, screen.getByRole('textbox', { name: /ICAO code/ }), 'KSYN');
    await typeInto(user, nameInput(), 'Synthetic Field');
    await typeInto(user, screen.getByRole('combobox', { name: /Timezone/ }), 'New_Yo');
    await user.click(screen.getByRole('option', { name: 'America/New_York' }));
    await typeInto(user, reason(), 'First setup.');
    await press('Save');
    await waitFor(() => expect(heading()).toHaveFocus());

    await press('Edit');
    await waitFor(() => expect(nameInput()).toHaveFocus());
  });

  it.each([
    ['a conflict', failureBody(409, 'CONCURRENT_MODIFICATION', false), 'was not saved'],
    ['an unknown outcome', unavailable, 'may or may not have happened'],
  ])('moves focus to the message after %s', async (_, refusal, message) => {
    fakeApi(settings, refusal);
    const { user } = show();
    await openEdit(user);

    await saveName(user, 'Typed Field');

    await waitFor(() => expect(screen.getByRole('status')).toHaveTextContent(message));
    expect(document.activeElement).toContainElement(screen.getByRole('status'));
    expect(document.activeElement).not.toBe(document.body);
  });

  it('keeps focus in the page when a conflict is reloaded', async () => {
    fakeApi(settings, failureBody(409, 'CONCURRENT_MODIFICATION', false));
    const { user } = show();
    await openEdit(user);
    await saveName(user, 'Typed Field');

    (await screen.findByRole('button', { name: 'Reload' })).focus();
    await user.keyboard('{Enter}');

    expect(screen.getByRole('heading', { level: 1 })).toHaveFocus();
  });

  it('shows settings saved with a timezone the browser does not know, in UTC', async () => {
    const stored = { ...settings, timezone: 'Mars/Olympus_Mons' };
    const api = fakeApi(stored);
    const { user, cache } = show();

    await screen.findByText('KSYN');
    expect(valueOf('Timezone')).toHaveTextContent('Mars/Olympus_Mons');
    expect(valueOf('Last updated')).toHaveTextContent(/ UTC \/ \d{2}:\d{2}Z$/);

    api.failNextRead();
    await act(() => cache.refetchQueries());
    await waitFor(() =>
      expect(screen.getByRole('status')).toHaveTextContent(/Last updated \d{2}:\d{2} UTC/),
    );

    await openEdit(user);
    expect(screen.getByRole('combobox', { name: /Timezone/ })).toHaveValue('Mars/Olympus_Mons');
  });

  it('closes the form for good when the write capability is withdrawn', async () => {
    fakeApi(settings);
    const { user, change } = show();
    await openEdit(user);
    await typeInto(user, nameInput(), 'Typed Field');

    change(reader);

    expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
    expect(screen.queryByRole('button')).not.toBeInTheDocument();
    change(writer);
    expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
    expect(button('Edit')).toBeInTheDocument();
  });
});
