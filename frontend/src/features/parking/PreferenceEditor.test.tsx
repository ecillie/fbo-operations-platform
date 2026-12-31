import { QueryClientProvider } from '@tanstack/react-query';
import { screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { http, HttpResponse } from 'msw';
import { describe, expect, it, vi } from 'vitest';

import { createApiClient, createQueryClient } from '../../api';
import { findAxeViolations } from '../../shared/testing/axe';
import {
  areaPreferencesResponse,
  jetCategory,
  pageResponse,
  pistonCategory,
  spotPreferencesResponse,
} from '../../shared/testing/parking';
import { renderThemed } from '../../shared/testing/render';
import { contractHandler, offContractHandler, server } from '../../shared/testing/server';
import { PreferenceEditor } from './PreferenceEditor';

const { meta } = areaPreferencesResponse;
const [areaPreference] = areaPreferencesResponse.data;
const [spotPreference] = spotPreferencesResponse.data;

const AREA_LIST = '/api/v1/parking-areas/{areaCode}/preferences';
const AREA_ONE = `${AREA_LIST}/{categoryCode}`;
const SPOT_LIST = '/api/v1/parking-spots/{spotCode}/preferences';
const SPOT_ONE = `${SPOT_LIST}/{categoryCode}`;
const AREA_URL = '/api/v1/parking-areas/APRON-1/preferences';

const refusal = (status: number, code: string, message: string) =>
  HttpResponse.json(
    { error: { code, message, requestId: meta.requestId, retryable: false } },
    { status },
  );

/** Serves the categories and a list of area preferences that a test can change. */
function serveArea(initial = [areaPreference]) {
  const state = { list: initial, reads: 0 };
  server.use(
    contractHandler(
      '/api/v1/aircraft-categories',
      'get',
      200,
      pageResponse([jetCategory, pistonCategory]),
    ),
    offContractHandler(AREA_LIST, 'get', () => {
      state.reads += 1;
      return HttpResponse.json({ data: state.list, meta });
    }),
  );
  return state;
}

/** Answers each removal of an area preference with `answer`; the shared handlers have no DELETE. */
function serveRemoval(answer: () => Response) {
  const removed: string[] = [];
  server.use(
    http.delete(`${AREA_URL}/:categoryCode`, ({ params }) => {
      removed.push(String(params.categoryCode));
      return answer();
    }),
  );
  return removed;
}

/** Records the body of each save of an area preference and answers it with `answer`. */
function serveSave(answer: (body: { rank: number }) => Response) {
  const bodies: unknown[] = [];
  server.use(
    offContractHandler(AREA_ONE, 'put', async (request) => {
      const body = (await request.json()) as { rank: number };
      bodies.push(body);
      return answer(body);
    }),
  );
  return bodies;
}

function show({
  kind = 'area',
  canEdit = true,
}: { kind?: 'area' | 'spot'; canEdit?: boolean } = {}) {
  const user = userEvent.setup();
  const client = createApiClient({
    session: { getCsrfToken: () => 'a'.repeat(64), onRefused: vi.fn() },
  });
  const view = renderThemed(
    <QueryClientProvider client={createQueryClient()}>
      <PreferenceEditor
        client={client}
        target={{ kind, code: kind === 'area' ? 'APRON-1' : 'A1' }}
        canEdit={canEdit}
      />
    </QueryClientProvider>,
  );
  return { user, ...view };
}

const rankOf = (name: string) => screen.findByRole('textbox', { name: `Rank for ${name}` });
const button = (name: string) => screen.getByRole('button', { name });
const newRank = () => screen.getByRole('textbox', { name: /Rank of the new category/ });

type User = ReturnType<typeof userEvent.setup>;

async function chooseCategory(user: User, name: string) {
  await user.click(screen.getByRole('combobox', { name: /New category/ }));
  await user.click(screen.getByRole('option', { name }));
}

async function retype(user: User, field: HTMLElement, text: string) {
  await user.clear(field);
  if (text) {
    await user.type(field, text);
  }
}

describe('PreferenceEditor', () => {
  it('lists the ranked categories and offers only the others for a new rank', async () => {
    serveArea();
    const { user, container } = show();

    await expect(rankOf('Jet')).resolves.toHaveValue('2');
    expect(screen.getByText(/A lower rank number is stronger/)).toBeInTheDocument();
    expect(screen.queryByText(/replaces the rank of its area/)).not.toBeInTheDocument();
    await expect(findAxeViolations(container)).resolves.toEqual([]);

    await user.click(screen.getByRole('combobox', { name: /New category/ }));
    expect(screen.getAllByRole('option').map((option) => option.textContent)).toEqual(['Piston']);
  });

  it('says on a spot that its rank replaces the rank of its area', async () => {
    serveArea();
    server.use(contractHandler(SPOT_LIST, 'get', 200, spotPreferencesResponse));
    show({ kind: 'spot' });

    await expect(rankOf('Jet')).resolves.toHaveValue(String(spotPreference.rank));
    expect(
      screen.getByText(/A rank set on this spot replaces the rank of its area/),
    ).toBeInTheDocument();
  });

  it('saves the rank of a spot to the spot', async () => {
    serveArea();
    const saved = { ...spotPreference, rank: 4 };
    server.use(
      contractHandler(SPOT_LIST, 'get', 200, spotPreferencesResponse),
      contractHandler(SPOT_ONE, 'put', 200, { data: saved, meta }),
    );
    const { user } = show({ kind: 'spot' });

    await retype(user, await rankOf('Jet'), '4');
    await user.click(button('Save rank for Jet'));

    await expect(screen.findByText('Saved')).resolves.toBeInTheDocument();
  });

  it('shows the ranks without controls to someone who cannot edit', async () => {
    serveArea();
    show({ canEdit: false });

    await expect(screen.findByRole('cell', { name: 'Jet' })).resolves.toBeInTheDocument();
    expect(screen.getByRole('cell', { name: '2' })).toBeInTheDocument();
    expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
    expect(screen.queryByRole('button')).not.toBeInTheDocument();
    expect(screen.queryByRole('combobox')).not.toBeInTheDocument();
  });

  it.each(['', '0', '32768', '1.5', '-1', '1e3', 'two'])(
    'does not save the rank %j',
    async (text) => {
      // The setup fails a test that sends a save, which nothing here answers.
      serveArea();
      const { user } = show();
      const field = await rankOf('Jet');

      await retype(user, field, text);
      await user.click(button('Save rank for Jet'));

      expect(field).toHaveAccessibleDescription('Enter a whole number from 1 to 32767.');
      expect(field).toHaveFocus();

      await chooseCategory(user, 'Piston');
      if (text) {
        await user.type(newRank(), text);
      }
      await user.click(button('Add'));

      expect(newRank()).toHaveAccessibleDescription('Enter a whole number from 1 to 32767.');
    },
  );

  it('asks for the category of a new rank and goes to that field', async () => {
    serveArea();
    const { user } = show();
    await rankOf('Jet');

    await user.type(newRank(), '3');
    await user.click(button('Add'));

    const category = screen.getByRole('combobox', { name: /New category/ });
    expect(category).toHaveAccessibleDescription('Choose a category.');
    expect(category).toHaveFocus();
  });

  it.each([1, 32767])('changes a rank to %i', async (rank) => {
    const state = serveArea();
    const bodies = serveSave((body) => {
      state.list = [{ ...areaPreference, rank: body.rank }];
      return HttpResponse.json({ data: state.list[0], meta });
    });
    const { user } = show();

    await retype(user, await rankOf('Jet'), ` ${rank} `);
    await user.click(button('Save rank for Jet'));

    await expect(screen.findByText('Saved')).resolves.toBeInTheDocument();
    expect(bodies).toEqual([{ rank }]);
    await expect(rankOf('Jet')).resolves.toHaveValue(String(rank));
  });

  it('adds a category, which then has its own row', async () => {
    const state = serveArea();
    const bodies = serveSave((body) => {
      const added = { ...areaPreference, categoryCode: 'PISTON', rank: body.rank };
      state.list = [areaPreference, added];
      return HttpResponse.json({ data: added, meta });
    });
    const { user } = show();
    await rankOf('Jet');

    await chooseCategory(user, 'Piston');
    await user.type(newRank(), '2');
    await user.click(button('Add'));

    await expect(rankOf('Piston')).resolves.toHaveValue('2');
    expect(bodies).toEqual([{ rank: 2 }]);
    expect(screen.getByText('There is no other aircraft category to add.')).toBeInTheDocument();
  });

  it('removes a category', async () => {
    const state = serveArea();
    const removed = serveRemoval(() => {
      state.list = [];
      return new HttpResponse(null, { status: 204 });
    });
    const { user } = show();
    await rankOf('Jet');

    await user.click(button('Remove Jet'));

    await expect(
      screen.findByText('No aircraft category prefers this area.'),
    ).resolves.toBeInTheDocument();
    await expect(screen.findByText('Saved')).resolves.toBeInTheDocument();
    expect(removed).toEqual(['JET']);
  });

  it('counts the removal of a rank that is already gone as done', async () => {
    const state = serveArea();
    serveRemoval(() => {
      state.list = [];
      return refusal(404, 'PARKING_PREFERENCE_NOT_FOUND', 'There is no such preference.');
    });
    const { user } = show();
    await rankOf('Jet');

    await user.click(button('Remove Jet'));

    await expect(
      screen.findByText('No aircraft category prefers this area.'),
    ).resolves.toBeInTheDocument();
    expect(screen.queryByText('There is no such preference.')).not.toBeInTheDocument();
    expect(screen.queryByRole('alert', { name: /problem/ })).not.toBeInTheDocument();
    expect(state.reads).toBe(2);
  });

  it.each([
    'PARKING_AREA_NOT_FOUND',
    'PARKING_SPOT_NOT_FOUND',
    'AIRCRAFT_CATEGORY_NOT_FOUND',
    'PARKING_PREFERENCE_NOT_FOUND',
  ])('shows the message of %s at the row and keeps what was typed', async (code) => {
    serveArea();
    serveSave(() => refusal(404, code, 'It is no longer there.'));
    const { user } = show();
    const field = await rankOf('Jet');

    await retype(user, field, '7');
    await user.click(button('Save rank for Jet'));

    const message = await screen.findByText('It is no longer there.');
    expect(field.closest('tr')).toContainElement(message);
    expect(field).toHaveValue('7');
    expect(screen.queryByText('Saved')).not.toBeInTheDocument();
  });

  it('reads the list again after a lost answer to a save and says it may have happened', async () => {
    const state = serveArea();
    serveSave(() => {
      state.list = [{ ...areaPreference, rank: 9 }];
      return HttpResponse.error();
    });
    const { user } = show();

    await retype(user, await rankOf('Jet'), '7');
    await user.click(button('Save rank for Jet'));

    await expect(
      screen.findByText(/The change may or may not have happened/),
    ).resolves.toBeInTheDocument();
    await waitFor(async () => expect(await rankOf('Jet')).toHaveValue('9'));
    expect(state.reads).toBe(2);
    expect(screen.queryByRole('button', { name: /Retry|Discard/ })).not.toBeInTheDocument();
  });

  it('says a removal may have happened when its answer is lost', async () => {
    const state = serveArea();
    serveRemoval(() => {
      state.list = [];
      return HttpResponse.error();
    });
    const { user } = show();
    await rankOf('Jet');

    await user.click(button('Remove Jet'));

    await expect(
      screen.findByText(/The change may or may not have happened/),
    ).resolves.toBeInTheDocument();
    await expect(
      screen.findByText('No aircraft category prefers this area.'),
    ).resolves.toBeInTheDocument();
  });
});
