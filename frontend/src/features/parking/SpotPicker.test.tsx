import { QueryClientProvider } from '@tanstack/react-query';
import { act, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { useState } from 'react';
import { describe, expect, it, vi } from 'vitest';

import { createApiClient, createQueryClient, type Schemas } from '../../api';
import { findAxeViolations } from '../../shared/testing/axe';
import { contractResponse } from '../../shared/testing/contract';
import { pageResponse, parkingSpot } from '../../shared/testing/parking';
import { renderThemed } from '../../shared/testing/render';
import { offContractHandler, server } from '../../shared/testing/server';
import { refusal } from '../../shared/testing/session';
import { SpotPicker, type SpotPickerChoice } from './SpotPicker';

type ParkingSpot = Schemas['ParkingSpot'];

const SPOTS = '/api/v1/parking-spots';

function spot(code: string, changes: Partial<ParkingSpot> = {}): ParkingSpot {
  return { ...parkingSpot(code), operationalStatus: 'AVAILABLE', ...changes };
}

const occupied = { occupied: true, available: false };
const outOfService = { operationalStatus: 'OUT_OF_SERVICE', available: false } as const;

/** An API whose spots and preferred codes a test can change between reads. */
function fakeApi(spots: ParkingSpot[], preferred: string[] = []) {
  const api = { spots, preferred, failing: null as 'all' | 'ranked' | null };
  server.use(
    offContractHandler(SPOTS, 'get', (request) => {
      const isRanked = new URL(request.url).searchParams.has('preferredForCategory');
      if (api.failing === (isRanked ? 'ranked' : 'all')) {
        return contractResponse(SPOTS, 'get', 503, refusal(503, 'DATABASE_UNAVAILABLE'))();
      }
      const items = isRanked
        ? api.spots
            .filter(({ code }) => api.preferred.includes(code))
            .map((of) => ({
              ...of,
              preference: { rank: 1, source: 'SPOT' as const, sourceCode: of.code },
            }))
        : api.spots;
      return contractResponse(SPOTS, 'get', 200, pageResponse(items))();
    }),
  );
  return api;
}

type Options = {
  currentSpotCode?: string | null;
  initial?: string | null;
  error?: string;
  disabled?: boolean;
};

function show({ currentSpotCode = null, initial = null, ...props }: Options = {}) {
  const session = { getCsrfToken: () => undefined, onRefused: vi.fn() };
  const client = createApiClient({ session });
  const cache = createQueryClient();
  // The retry rules have their own tests; here a failure should show at once.
  cache.setDefaultOptions({ queries: { retry: false } });
  const onChange = vi.fn<(choice: SpotPickerChoice) => void>();

  function Form() {
    const [value, setValue] = useState(initial);
    const [change] = useState(() => (choice: SpotPickerChoice) => {
      onChange(choice);
      setValue(choice.spotCode);
    });
    return (
      <SpotPicker
        {...props}
        client={client}
        id="spot"
        categoryCode="JET"
        currentSpotCode={currentSpotCode}
        value={value}
        onChange={change}
      />
    );
  }

  const view = renderThemed(
    <QueryClientProvider client={cache}>
      <Form />
    </QueryClientProvider>,
  );
  const refresh = () => act(() => cache.refetchQueries());
  return { ...view, onChange, refresh, user: userEvent.setup() };
}

const picker = () => screen.findByRole('combobox', { name: /Parking spot/ });
const option = (code: string) => screen.getByRole('option', { name: new RegExp(`^${code},`) });
const message = () => screen.getByRole('status');

type User = ReturnType<typeof userEvent.setup>;

async function choose(user: User, code: string) {
  await user.click(await picker());
  await user.click(option(code));
}

describe('SpotPicker', () => {
  it('lists every spot with why it is blocked, its present spot and the preferred spots', async () => {
    fakeApi(
      [
        spot('A1', outOfService),
        spot('A2', { available: false }),
        spot('A3', occupied),
        spot('P1'),
        spot('S1', occupied),
        spot('U1'),
      ],
      ['P1'],
    );
    const { user, container } = show({ currentSpotCode: 'S1' });
    await picker();
    await expect(findAxeViolations(container)).resolves.toEqual([]);

    await user.click(await picker());

    expect(screen.getAllByRole('option').map((item) => item.textContent)).toEqual([
      'P1, Stand P1 · Preferred',
      'S1, Stand S1 · Present spot',
      'U1, Stand U1',
      'A1, Stand A1 · Out of service',
      'A2, Stand A2 · Area closed',
      'A3, Stand A3 · Occupied',
    ]);
    for (const code of ['A1', 'A2', 'A3', 'S1']) {
      expect(option(code)).toHaveAttribute('aria-disabled', 'true');
    }
    for (const code of ['P1', 'U1']) {
      expect(option(code)).not.toHaveAttribute('aria-disabled');
    }
  });

  it('does not offer the present spot when it is out of service', async () => {
    fakeApi([spot('S1', { ...outOfService, occupied: true })]);
    const { user } = show({ currentSpotCode: 'S1' });

    await user.click(await picker());

    expect(option('S1')).toHaveTextContent('S1, Stand S1 · Present spot · Out of service');
    expect(option('S1')).toHaveAttribute('aria-disabled', 'true');
  });

  it('chooses with the keyboard alone and reports the preferred spot passed over', async () => {
    fakeApi([spot('A1', occupied), spot('P1'), spot('U1')], ['P1']);
    const { user, onChange } = show();
    const select = await picker();

    await user.tab();
    expect(select).toHaveFocus();
    await user.keyboard('{Enter}');
    await user.keyboard('{ArrowDown}{Enter}');

    expect(onChange).toHaveBeenCalledExactlyOnceWith({ spotCode: 'U1', passesOver: 'P1' });
    expect(message()).toHaveTextContent('This choice passes over preferred spot P1.');
    expect(select).toHaveTextContent('U1, Stand U1');

    await user.keyboard('{Enter}');
    await user.keyboard('{ArrowUp}{Enter}');

    expect(onChange).toHaveBeenLastCalledWith({ spotCode: 'P1', passesOver: null });
    expect(onChange).toHaveBeenCalledTimes(2);
    expect(message()).toBeEmptyDOMElement();
  });

  it.each([
    ['is taken', occupied, 'another aircraft took it'],
    ['goes out of service', outOfService, 'it went out of service'],
    ['is in an area that closed', { available: false }, 'its area closed'],
  ])('clears the choice when the spot %s', async (_, changes, reason) => {
    const api = fakeApi([spot('U1'), spot('U2')]);
    const { user, onChange, refresh } = show();
    await choose(user, 'U1');

    api.spots = [spot('U1', changes), spot('U2')];
    await refresh();

    await waitFor(() =>
      expect(onChange).toHaveBeenLastCalledWith({ spotCode: null, passesOver: null }),
    );
    expect(message()).toHaveTextContent(`The choice of spot U1 was cleared: ${reason}.`);
    expect(await picker()).not.toHaveTextContent('U1');

    await choose(user, 'U2');

    expect(message()).toBeEmptyDOMElement();
  });

  it('clears a choice of the spot the aircraft already stands on', async () => {
    fakeApi([spot('S1', occupied), spot('U1')]);
    const { onChange } = show({ currentSpotCode: 'S1', initial: 'S1' });

    await picker();

    expect(onChange).toHaveBeenCalledExactlyOnceWith({ spotCode: null, passesOver: null });
    expect(message()).toHaveTextContent(
      'The choice of spot S1 was cleared: the aircraft already stands there.',
    );
  });

  it('reports a change of the preferred spot passed over, and only a change', async () => {
    const api = fakeApi([spot('P1'), spot('P2'), spot('U1')], ['P1', 'P2']);
    const { user, onChange, refresh } = show();
    await choose(user, 'U1');

    await refresh();
    expect(onChange).toHaveBeenCalledExactlyOnceWith({ spotCode: 'U1', passesOver: 'P1' });

    api.spots = [spot('P1', occupied), spot('P2'), spot('U1')];
    await refresh();

    await waitFor(() =>
      expect(onChange).toHaveBeenLastCalledWith({ spotCode: 'U1', passesOver: 'P2' }),
    );
    expect(message()).toHaveTextContent('This choice passes over preferred spot P2.');

    api.preferred = [];
    await refresh();

    await waitFor(() =>
      expect(onChange).toHaveBeenLastCalledWith({ spotCode: 'U1', passesOver: null }),
    );
    expect(onChange).toHaveBeenCalledTimes(3);
    expect(message()).toBeEmptyDOMElement();
  });

  it.each(['all', 'ranked'] as const)(
    'offers no choice when the %s spots cannot be read, until a retry works',
    async (failing) => {
      const api = fakeApi([spot('U1')]);
      api.failing = failing;
      const { user, onChange, container } = show({ initial: 'U1' });

      expect(await screen.findByRole('alert')).toHaveTextContent('The spots could not be loaded.');
      expect(screen.queryByRole('combobox')).not.toBeInTheDocument();
      expect(onChange).not.toHaveBeenCalled();
      await expect(findAxeViolations(container)).resolves.toEqual([]);

      api.failing = null;
      await user.click(screen.getByRole('button', { name: 'Retry' }));

      expect(await picker()).toHaveTextContent('U1, Stand U1');
    },
  );

  it('keeps the choice when a later read fails', async () => {
    const api = fakeApi([spot('U1')]);
    const { user, onChange, refresh } = show();
    await choose(user, 'U1');

    api.failing = 'ranked';
    await refresh();

    expect(await picker()).toHaveTextContent('U1, Stand U1');
    expect(onChange).toHaveBeenCalledOnce();
  });

  it('shows the error of the form and can be disabled', async () => {
    fakeApi([spot('U1')]);
    show({ error: 'Choose a spot.', disabled: true });

    const select = await picker();

    expect(select).toHaveAccessibleDescription('Choose a spot.');
    expect(select).toHaveAttribute('aria-disabled', 'true');
  });
});
