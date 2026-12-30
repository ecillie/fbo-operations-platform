import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { ComponentProps } from 'react';
import { describe, expect, it, vi } from 'vitest';

import { AppTheme } from '../../shared';
import { saveRequest, settingsResponse } from '../../shared/testing/airportSettings';
import { findAxeViolations } from '../../shared/testing/axe';
import { renderThemed } from '../../shared/testing/render';
import { AirportSettingsForm } from './AirportSettingsForm';

const settings = settingsResponse.data;

function show(props: Partial<ComponentProps<typeof AirportSettingsForm>> = {}) {
  const onSubmit = vi.fn();
  const onCancel = vi.fn();
  const user = userEvent.setup();
  const form = (changed: typeof props) => (
    <AirportSettingsForm onSubmit={onSubmit} onCancel={onCancel} {...props} {...changed} />
  );
  const view = renderThemed(form({}));
  const update = (changed: typeof props) =>
    view.rerender(
      <AppTheme>
        <main>{form(changed)}</main>
      </AppTheme>,
    );
  return { ...view, user, onSubmit, onCancel, update };
}

const field = (name: RegExp) => screen.getByRole('textbox', { name });
const icao = () => field(/ICAO code/);
const airportName = () => field(/^Name/);
const iata = () => field(/IATA code/);
const reason = () => field(/Reason for the change/);
const timezone = () => screen.getByRole('combobox', { name: /Timezone/ });
const save = () => screen.getByRole('button', { name: 'Save' });
const summary = () => screen.getByRole('alert', { name: 'There is a problem' });
const listed = () =>
  within(summary())
    .getAllByRole('listitem')
    .map((entry) => entry.textContent);

type User = ReturnType<typeof userEvent.setup>;

async function replace(user: User, input: HTMLElement, value: string) {
  await user.clear(input);
  await user.click(input);
  await user.paste(value);
}

async function pickTimezone(user: User, search: string, name: string) {
  await user.clear(timezone());
  await user.type(timezone(), search);
  await user.click(screen.getByRole('option', { name }));
}

describe('AirportSettingsForm', () => {
  it('sends a first setup with trimmed values and no IATA code as null', async () => {
    const { user, onSubmit } = show();

    await replace(user, icao(), ' KSYN ');
    await replace(user, airportName(), ' Synthetic Field ');
    await pickTimezone(user, 'New_Yo', 'America/New_York');
    await replace(user, reason(), ' Initial setup of the airport. ');
    await user.click(save());

    expect(onSubmit).toHaveBeenCalledExactlyOnceWith(saveRequest);
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  });

  it('has no accessibility violations on first setup', async () => {
    const { container } = show();

    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });

  it('keeps the open timezone list inside the page landmark', async () => {
    const { user } = show();

    await user.click(timezone());

    expect(screen.getByRole('main')).toContainElement(screen.getByRole('listbox'));
  });

  it('lists every missing value in a focused summary and sends nothing', async () => {
    const { user, onSubmit, container } = show();

    await user.click(save());

    expect(summary()).toHaveFocus();
    expect(listed()).toEqual([
      'The ICAO code must be 4 letters or digits.',
      'The airport name must be 1 to 160 characters.',
      'Choose a timezone.',
      'The reason must be 1 to 500 characters.',
    ]);
    expect(timezone()).toHaveAttribute('aria-invalid', 'true');
    expect(timezone()).toHaveAccessibleDescription('Choose a timezone.');
    expect(onSubmit).not.toHaveBeenCalled();
    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });

  it('refuses values beyond the limits', async () => {
    const { user, onSubmit } = show({ settings });

    await replace(user, airportName(), 'a'.repeat(161));
    await replace(user, iata(), 'SY');
    await replace(user, reason(), 'a'.repeat(501));
    await user.click(save());

    expect(summary()).toHaveFocus();
    expect(listed()).toEqual([
      'The airport name must be 1 to 160 characters.',
      'The IATA code must be 3 letters or digits, or left empty.',
      'The reason must be 1 to 500 characters.',
    ]);
    expect(onSubmit).not.toHaveBeenCalled();
  });

  it('accepts values at the limits, counting characters as the server does', async () => {
    const { user, onSubmit } = show({ settings });
    // Each of these characters takes two UTF-16 units.
    const name = '🛩'.repeat(160);
    const why = 'a'.repeat(500);

    await replace(user, airportName(), name);
    await replace(user, iata(), 'S1N');
    await replace(user, reason(), why);
    await user.click(save());

    expect(onSubmit).toHaveBeenCalledExactlyOnceWith({
      ...saveRequest,
      name,
      iataCode: 'S1N',
      reason: why,
    });
  });

  it.each([
    ['the first half of a pair', '\ud83d'],
    ['the second half of a pair', '\ude00'],
    ['NUL', '\0'],
  ])('refuses %s in the name and the reason and sends nothing', async (_, character) => {
    const { user, onSubmit } = show({ settings });

    await replace(user, airportName(), `a${character}b`);
    await replace(user, reason(), `a${character}b`);
    await user.click(save());

    expect(listed()).toEqual([
      'The airport name holds a character that cannot be saved.',
      'The reason holds a character that cannot be saved.',
    ]);
    expect(airportName()).toHaveAccessibleDescription(
      'The airport name holds a character that cannot be saved.',
    );
    expect(reason()).toHaveAccessibleDescription(
      'The reason holds a character that cannot be saved.',
    );
    expect(onSubmit).not.toHaveBeenCalled();
  });

  it('accepts a whole pair in the name and the reason', async () => {
    const { user, onSubmit } = show({ settings });
    const text = 'a\u{1f600}b';

    await replace(user, airportName(), text);
    await replace(user, reason(), text);
    await user.click(save());

    expect(onSubmit).toHaveBeenCalledExactlyOnceWith({ ...saveRequest, name: text, reason: text });
  });

  it.each(['KSY', 'KSYNN', 'KS-N'])('refuses the ICAO code %s on first setup', async (code) => {
    const { user } = show();

    await user.type(icao(), code);
    await user.click(save());

    expect(icao()).toHaveAccessibleDescription('The ICAO code must be 4 letters or digits.');
  });

  it('fills the form from the settings and locks the ICAO code', async () => {
    const { user } = show({ settings: { ...settings, iataCode: 'SYN' } });

    expect(icao()).toHaveValue('KSYN');
    expect(icao()).toHaveAttribute('readonly');
    expect(airportName()).toHaveValue('Synthetic Field');
    expect(iata()).toHaveValue('SYN');
    expect(timezone()).toHaveValue('America/New_York');
    expect(reason()).toHaveValue('');
    await user.type(icao(), 'X');
    expect(icao()).toHaveValue('KSYN');
  });

  it('keeps a saved timezone the browser does not list', async () => {
    const zone = 'Etc/Unlisted';
    const { user, onSubmit } = show({ settings: { ...settings, timezone: zone } });
    expect(timezone()).toHaveValue(zone);

    await pickTimezone(user, 'New_Yo', 'America/New_York');
    await pickTimezone(user, 'Unlisted', zone);
    await user.type(reason(), saveRequest.reason);
    await user.click(save());

    expect(onSubmit).toHaveBeenCalledExactlyOnceWith({ ...saveRequest, timezone: zone });
  });

  it('keeps the typed values when newer settings arrive', async () => {
    const { user, update } = show({ settings });
    await replace(user, airportName(), 'Typed Field');

    update({ settings: { ...settings, name: 'Other Field', timezone: 'Europe/Paris' } });

    expect(airportName()).toHaveValue('Typed Field');
    expect(timezone()).toHaveValue('America/New_York');
  });

  it('leaves the ICAO code editable if settings appear during a first setup', async () => {
    const { user, update } = show();
    await user.type(icao(), 'KOTH');

    update({ settings });

    expect(icao()).toHaveValue('KOTH');
    expect(icao()).not.toHaveAttribute('readonly');
  });

  it('shows server errors in the summary and on the field', () => {
    const { update } = show({ settings });

    update({
      attempt: 1,
      serverErrors: [
        { field: 'timezone', message: 'The server does not know that timezone.' },
        { field: 'elsewhere', message: 'The save was refused.' },
      ],
    });

    expect(summary()).toHaveFocus();
    expect(listed()).toEqual(['The server does not know that timezone.', 'The save was refused.']);
    expect(within(summary()).getAllByRole('link')).toHaveLength(1);
    expect(timezone()).toHaveAccessibleDescription('The server does not know that timezone.');
  });

  it('moves focus back to the summary for a failed check after a server error', async () => {
    const { user } = show({
      settings,
      attempt: 1,
      serverErrors: [{ message: 'The save was refused.' }],
    });
    await user.click(reason());

    await user.click(save());

    expect(summary()).toHaveFocus();
    expect(listed()).toEqual(['The reason must be 1 to 500 characters.']);
  });

  it('cannot be saved again while a save is pending', async () => {
    const { user, onSubmit } = show({ settings, pending: true });

    await user.type(airportName(), '{Enter}');

    expect(screen.getByRole('button', { name: /Save/ })).toBeDisabled();
    expect(onSubmit).not.toHaveBeenCalled();
  });

  it('cancels without sending', async () => {
    const { user, onSubmit, onCancel } = show({ settings });

    await user.click(screen.getByRole('button', { name: 'Cancel' }));

    expect(onCancel).toHaveBeenCalledOnce();
    expect(onSubmit).not.toHaveBeenCalled();
  });
});
