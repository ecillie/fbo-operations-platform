import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { ReactNode } from 'react';
import { describe, expect, it, vi } from 'vitest';

import { ApiFailure, type ApiFailureKind, type Schemas } from '../../api';
import { AppTheme } from '../../shared';
import { findAxeViolations } from '../../shared/testing/axe';
import { areaTreeResponse, parkingSpot } from '../../shared/testing/parking';
import { renderThemed } from '../../shared/testing/render';
import { AreaForm } from './AreaForm';
import { SpotForm } from './SpotForm';

const tree: Schemas['ParkingArea'][] = areaTreeResponse.data;
const [apron] = tree;
const [rowA] = apron.children;
const hangar = { ...apron, code: 'HANGAR', name: 'Hangar', children: [] };
const areas = [apron, hangar];
const spot = { ...parkingSpot('A1'), operationalStatus: 'AVAILABLE' as const, preference: null };

const refusal = (init: Partial<ConstructorParameters<typeof ApiFailure>[0]> = {}) =>
  new ApiFailure({ kind: 'conflict', message: 'The request was refused.', ...init });

type State = { saving?: boolean; failure?: ApiFailure | null };

function show(form: (state: Required<State>) => ReactNode) {
  const user = userEvent.setup();
  const content = ({ saving = false, failure = null }: State) => form({ saving, failure });
  const view = renderThemed(content({}));
  const update = (state: State) =>
    view.rerender(
      <AppTheme>
        <main>{content(state)}</main>
      </AppTheme>,
    );
  return { ...view, user, update };
}

function newArea() {
  const onSubmit = vi.fn();
  const view = show((state) => <AreaForm areas={areas} onSubmit={onSubmit} {...state} />);
  return { ...view, onSubmit };
}

function existingArea(record = rowA) {
  const onSubmit = vi.fn();
  const view = show((state) => (
    <AreaForm record={record} areas={areas} onSubmit={onSubmit} {...state} />
  ));
  return { ...view, onSubmit };
}

function newSpot() {
  const onSubmit = vi.fn();
  const view = show((state) => <SpotForm areas={areas} onSubmit={onSubmit} {...state} />);
  return { ...view, onSubmit };
}

function existingSpot() {
  const onSubmit = vi.fn();
  const view = show((state) => (
    <SpotForm record={spot} areas={areas} onSubmit={onSubmit} {...state} />
  ));
  return { ...view, onSubmit };
}

const field = (name: RegExp) => screen.getByRole('textbox', { name });
const code = () => field(/^Code/);
const recordName = () => field(/^Name/);
const notes = () => field(/^Notes/);
const parent = () => screen.getByRole('combobox', { name: /Parent area/ });
const area = () => screen.getByRole('combobox', { name: /^Area/ });
const save = () => screen.getByRole('button', { name: /Save/ });
const summary = () => screen.getByRole('alert', { name: 'There is a problem' });
const listed = () =>
  within(summary())
    .getAllByRole('listitem')
    .map((entry) => entry.textContent);
const options = () => screen.getAllByRole('option').map((option) => option.textContent);

type User = ReturnType<typeof userEvent.setup>;

async function choose(user: User, select: HTMLElement, name: string) {
  await user.click(select);
  await user.click(screen.getByRole('option', { name }));
}

describe.each([
  ['AreaForm', AreaForm],
  ['SpotForm', SpotForm],
])('%s unsaved values', (_, Form) => {
  it('tells when the typed values start and stop differing from the first ones', async () => {
    const onUnsavedChange = vi.fn();
    const { user } = show((state) => (
      <Form areas={areas} onSubmit={vi.fn()} onUnsavedChange={onUnsavedChange} {...state} />
    ));
    expect(onUnsavedChange).not.toHaveBeenCalled();

    await user.type(recordName(), 'Bay');
    expect(onUnsavedChange.mock.calls).toEqual([[true]]);

    await user.clear(recordName());
    expect(onUnsavedChange.mock.calls).toEqual([[true], [false]]);
  });
});

describe.each([
  ['AreaForm', existingArea],
  ['SpotForm', existingSpot],
])('%s characters', (_, existing) => {
  it.each([
    ['the first half of a pair', '\ud83d'],
    ['the second half of a pair', '\ude00'],
    ['NUL', '\0'],
  ])('refuses %s in the name and the notes and sends nothing', async (_, character) => {
    const { user, onSubmit } = existing();

    for (const input of [recordName(), notes()]) {
      await user.click(input);
      await user.paste(`a${character}b`);
    }
    await user.click(save());

    expect(listed()).toEqual([
      'The name holds a character that cannot be saved.',
      'The notes hold a character that cannot be saved.',
    ]);
    expect(recordName()).toHaveAccessibleDescription(
      'The name holds a character that cannot be saved.',
    );
    expect(notes()).toHaveAccessibleDescription('The notes hold a character that cannot be saved.');
    expect(onSubmit).not.toHaveBeenCalled();
  });

  it('counts a whole pair as one character of the name and accepts one in the notes', async () => {
    const { user, onSubmit } = existing();
    const longest = '\u{1f600}'.repeat(120);

    await user.clear(recordName());
    await user.paste(`${longest}a`);
    await user.click(save());

    expect(listed()).toEqual(['The name must be 1 to 120 characters.']);
    expect(onSubmit).not.toHaveBeenCalled();

    await user.type(recordName(), '{Backspace}');
    await user.click(notes());
    await user.paste('a\u{1f600}b');
    await user.click(save());

    expect(onSubmit).toHaveBeenCalledExactlyOnceWith(
      expect.objectContaining({ name: longest, notes: 'a\u{1f600}b' }),
    );
  });
});

describe('AreaForm', () => {
  it('sends a new area with trimmed values, no parent and no notes as null', async () => {
    const { user, onSubmit } = newArea();

    await user.type(code(), ' ramp-2 ');
    await user.type(recordName(), ' South ramp ');
    await user.type(notes(), '   ');
    await user.click(save());

    expect(onSubmit).toHaveBeenCalledExactlyOnceWith({
      code: 'ramp-2',
      parentAreaCode: null,
      name: 'South ramp',
      notes: null,
    });
  });

  it('sends the chosen parent and notes of several lines', async () => {
    const { user, onSubmit } = newArea();

    await user.type(code(), 'B1');
    await choose(user, parent(), 'Main apron / Row A');
    await user.type(recordName(), 'Bay 1');
    await user.type(notes(), 'Tight turn.{Enter}Tow only.');
    await user.click(save());

    expect(onSubmit).toHaveBeenCalledExactlyOnceWith({
      code: 'B1',
      parentAreaCode: 'ROW_A',
      name: 'Bay 1',
      notes: 'Tight turn.\nTow only.',
    });
  });

  it('lists each area by its full path, and no parent', async () => {
    const { user } = newArea();

    await user.click(parent());

    expect(options()).toEqual([
      'No parent (top-level area)',
      'Main apron',
      'Main apron / Row A',
      'Hangar',
    ]);
    expect(screen.getByRole('main')).toContainElement(screen.getByRole('listbox'));
  });

  it('leaves the area itself and those inside it out of the parents', async () => {
    const { user } = existingArea(apron);

    await user.click(parent());

    expect(options()).toEqual(['No parent (top-level area)', 'Hangar']);
  });

  it('shows the code of an existing area as text and sends none', async () => {
    const { user, onSubmit } = existingArea();

    expect(screen.getByText('Code: ROW_A')).toBeInTheDocument();
    expect(screen.queryByRole('textbox', { name: /^Code/ })).not.toBeInTheDocument();
    expect(parent()).toHaveTextContent('Main apron');
    await user.click(save());

    expect(onSubmit).toHaveBeenCalledExactlyOnceWith({
      parentAreaCode: 'APRON-1',
      name: 'Row A',
      notes: null,
    });
  });

  it('lists the missing values in a focused summary and sends nothing', async () => {
    const { user, onSubmit, container } = newArea();

    await user.click(save());

    expect(summary()).toHaveFocus();
    expect(listed()).toEqual([
      'The code must be 1 to 32 letters, digits, hyphens or underscores, starting with a letter or digit.',
      'The name must be 1 to 120 characters.',
    ]);
    expect(onSubmit).not.toHaveBeenCalled();
    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });

  it('shows field errors on their fields and in the summary', () => {
    const { update } = newArea();

    update({
      failure: refusal({
        kind: 'invalid-request',
        fieldErrors: [
          { field: 'code', code: 'Pattern', message: 'The code is not allowed.' },
          { field: 'parentAreaCode', code: 'Pattern', message: 'The parent is not allowed.' },
        ],
      }),
    });

    expect(summary()).toHaveFocus();
    expect(listed()).toEqual(['The code is not allowed.', 'The parent is not allowed.']);
    expect(within(summary()).getAllByRole('link')).toHaveLength(2);
    expect(code()).toHaveAccessibleDescription('The code is not allowed.');
    expect(parent()).toHaveAccessibleDescription('The parent is not allowed.');
  });

  it('says that the code or the name of a new area is already used', () => {
    const { update } = newArea();

    update({ failure: refusal({ code: 'PARKING_CONFLICT' }) });

    expect(summary()).toHaveFocus();
    expect(listed()).toEqual(['The code or the name is already used.']);
  });

  it('says that the name of an existing area is already used', () => {
    const { update } = existingArea();

    update({ failure: refusal({ code: 'PARKING_CONFLICT' }) });

    expect(listed()).toEqual(['The name is already used.']);
  });

  it('names the occupied spots that refuse the save', () => {
    const { update } = existingArea();

    update({
      failure: refusal({
        code: 'PARKING_SPOT_OCCUPIED',
        details: { parkingSpotCodes: 'A1,A2' },
      }),
    });

    expect(listed()).toEqual(['The save would close occupied spots: A1, A2.']);
  });

  it('moves focus back to the summary for each new refusal', async () => {
    const { user, update } = newArea();
    update({ failure: refusal({ code: 'PARKING_CONFLICT' }) });
    await user.click(recordName());

    update({ failure: refusal({ code: 'PARKING_CONFLICT' }) });

    expect(summary()).toHaveFocus();
  });

  it.each<[string, ApiFailureKind, string | undefined]>([
    ['a concurrent change', 'conflict', 'CONCURRENT_MODIFICATION'],
    ['an unknown outcome', 'unknown-outcome', undefined],
  ])('leaves %s to the page', (_, kind, errorCode) => {
    const { update } = newArea();

    update({ failure: refusal({ kind, code: errorCode }) });

    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  });

  it('cannot be sent again while a save is running', async () => {
    const { user, update, onSubmit } = existingArea();
    update({ saving: true });

    await user.type(recordName(), '{Enter}');

    expect(save()).toBeDisabled();
    expect(onSubmit).not.toHaveBeenCalled();
  });
});

describe('SpotForm', () => {
  it('needs an area and offers no empty choice', async () => {
    const { user, onSubmit, container } = newSpot();

    await user.type(code(), 'A9');
    await user.type(recordName(), 'Stand A9');
    await user.click(save());

    expect(listed()).toEqual(['Choose an area.']);
    expect(area()).toHaveAccessibleDescription('Choose an area.');
    expect(onSubmit).not.toHaveBeenCalled();
    await expect(findAxeViolations(container)).resolves.toEqual([]);

    await user.click(area());

    expect(options()).toEqual(['Main apron', 'Main apron / Row A', 'Hangar']);
  });

  it('sends a new spot with its code and no notes as null', async () => {
    const { user, onSubmit } = newSpot();

    await user.type(code(), 'A9');
    await choose(user, area(), 'Hangar');
    await user.type(recordName(), ' Stand A9 ');
    await user.click(save());

    expect(onSubmit).toHaveBeenCalledExactlyOnceWith({
      code: 'A9',
      areaCode: 'HANGAR',
      name: 'Stand A9',
      notes: null,
    });
  });

  it('shows the code of an existing spot as text and sends none', async () => {
    const { user, onSubmit } = existingSpot();

    expect(screen.getByText('Code: A1')).toBeInTheDocument();
    expect(screen.queryByRole('textbox', { name: /^Code/ })).not.toBeInTheDocument();
    await user.type(notes(), 'Near the fence.');
    await user.click(save());

    expect(onSubmit).toHaveBeenCalledExactlyOnceWith({
      areaCode: 'APRON-1',
      name: 'Stand A1',
      notes: 'Near the fence.',
    });
  });

  it('shows a refusal of the area on its field and in the summary', () => {
    const { update } = existingSpot();

    update({
      failure: refusal({
        kind: 'not-found',
        message: 'No area has this code.',
        details: { field: 'areaCode' },
      }),
    });

    expect(listed()).toEqual(['No area has this code.']);
    expect(area()).toHaveAccessibleDescription('No area has this code.');
  });

  it('cannot be sent again while a save is running', async () => {
    const { user, update, onSubmit } = existingSpot();
    update({ saving: true });

    await user.type(recordName(), '{Enter}');

    expect(save()).toBeDisabled();
    expect(onSubmit).not.toHaveBeenCalled();
  });
});
