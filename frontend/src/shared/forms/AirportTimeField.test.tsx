import { fireEvent, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { useState } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { AirportTimeField, type AirportTimeValue, AppTheme } from '../index';
import { findAxeViolations } from '../testing/axe';
import { renderThemed } from '../testing/render';

const EMPTY: AirportTimeValue = { utc: null, problem: null };
const INCOMPLETE: AirportTimeValue = { utc: null, problem: 'Enter a full date and time' };
const OUTSIDE_YEARS = 'Enter a time in the years 1 to 9999';

function renderField(initial: AirportTimeValue = EMPTY, timeZone = 'America/New_York') {
  const onChange = vi.fn<(value: AirportTimeValue) => void>();
  function Form() {
    const [value, setValue] = useState(initial);
    return (
      <>
        <AirportTimeField
          id="arrival"
          label="Arrival"
          timeZone={timeZone}
          value={value}
          onChange={(next) => {
            onChange(next);
            setValue(next);
          }}
        />
        <button type="button" onClick={() => setValue(EMPTY)}>
          Reset
        </button>
        <button type="button" onClick={() => setValue(INCOMPLETE)}>
          Ask for a time
        </button>
      </>
    );
  }
  return { onChange, ...renderThemed(<Form />) };
}

const input = () => screen.getByLabelText<HTMLInputElement>(/^Arrival \(/);
const type = (local: string) => fireEvent.change(input(), { target: { value: local } });
const radio = (name: string) => screen.getByRole('radio', { name });

// jsdom never reports badInput, which a browser does for a half-typed date and time.
function setBadInput(badInput: boolean) {
  Object.defineProperty(input(), 'validity', { value: { badInput }, configurable: true });
}

afterEach(() => {
  vi.restoreAllMocks();
});

describe('airport time field', () => {
  it('names the airport zone and hands the form a UTC moment', () => {
    const { onChange } = renderField();
    expect(input()).toHaveAccessibleName('Arrival (America/New_York)');
    expect(onChange).not.toHaveBeenCalled();

    type('2026-07-01T12:30');
    expect(onChange).toHaveBeenLastCalledWith({ utc: '2026-07-01T16:30:00Z', problem: null });
    expect(input()).toHaveValue('2026-07-01T12:30');
    expect(screen.queryByRole('radio')).not.toBeInTheDocument();

    type('');
    expect(onChange).toHaveBeenLastCalledWith(EMPTY);
  });

  it('asks which of a repeated time is meant', async () => {
    const user = userEvent.setup();
    const { onChange } = renderField();

    type('2026-11-01T01:30');
    expect(onChange).toHaveBeenLastCalledWith({
      utc: null,
      problem: 'This time occurs twice at the airport: choose which one you mean',
    });
    expect(input()).toHaveValue('2026-11-01T01:30');
    expect(input()).toHaveAccessibleDescription(/occurs twice/);
    expect(screen.getByRole('group', { name: 'Which of the two times?' })).toBeInTheDocument();
    expect(radio('UTC-04:00')).not.toBeChecked();
    expect(radio('UTC-05:00')).not.toBeChecked();

    await user.click(radio('UTC-05:00'));
    expect(onChange).toHaveBeenLastCalledWith({ utc: '2026-11-01T06:30:00Z', problem: null });
    expect(radio('UTC-05:00')).toBeChecked();
    expect(input()).toHaveAttribute('aria-invalid', 'false');
  });

  it('says that a skipped time does not exist', () => {
    const { onChange } = renderField();

    type('2026-03-08T02:30');
    expect(onChange).toHaveBeenLastCalledWith({
      utc: null,
      problem: 'This time does not exist at the airport: the clocks skip it',
    });
    expect(input()).toHaveValue('2026-03-08T02:30');
    expect(input()).toHaveAttribute('aria-invalid', 'true');
    expect(input()).toHaveAccessibleDescription(/does not exist/);
  });

  it('shows a given moment of a repeated pair as chosen without changing it', () => {
    const { onChange } = renderField({ utc: '2026-11-01T05:30:45Z', problem: null });

    expect(input()).toHaveValue('2026-11-01T01:30');
    expect(radio('UTC-04:00')).toBeChecked();
    fireEvent.blur(input());
    expect(onChange).not.toHaveBeenCalled();
  });

  it('follows a value set from outside after the person typed', async () => {
    const user = userEvent.setup();
    renderField();

    type('2026-03-08T02:30');
    await user.click(screen.getByRole('button', { name: 'Reset' }));

    expect(input()).toHaveValue('');
    expect(input()).toHaveAttribute('aria-invalid', 'false');
  });

  it('reports a half-typed time when the field is left or Enter is pressed', () => {
    const { onChange } = renderField();

    setBadInput(true);
    fireEvent.keyDown(input(), { key: 'Enter' });
    expect(onChange).toHaveBeenLastCalledWith(INCOMPLETE);

    setBadInput(false);
    fireEvent.blur(input());
    expect(onChange).toHaveBeenLastCalledWith(EMPTY);

    setBadInput(true);
    fireEvent.blur(input());
    expect(onChange).toHaveBeenLastCalledWith(INCOMPLETE);
    expect(input()).toHaveAccessibleDescription('Enter a full date and time');
  });

  it('reports an emptied field only for what the person typed, not for a problem the form gave', () => {
    const { onChange } = renderField(INCOMPLETE);

    fireEvent.blur(input());
    fireEvent.keyDown(input(), { key: 'Enter' });
    expect(onChange).not.toHaveBeenCalled();
    expect(input()).toHaveAccessibleDescription('Enter a full date and time');

    setBadInput(true);
    fireEvent.blur(input());
    setBadInput(false);
    fireEvent.blur(input());
    expect(onChange).toHaveBeenLastCalledWith(EMPTY);
  });

  it('forgets a half-typed time once the form gives another value', async () => {
    const user = userEvent.setup();
    const { onChange } = renderField();

    setBadInput(true);
    fireEvent.blur(input());
    expect(onChange).toHaveBeenLastCalledWith(INCOMPLETE);
    setBadInput(false);
    await user.click(screen.getByRole('button', { name: 'Reset' }));
    await user.click(screen.getByRole('button', { name: 'Ask for a time' }));
    expect(input()).toHaveAccessibleDescription('Enter a full date and time');

    onChange.mockClear();
    fireEvent.blur(input());
    expect(onChange).not.toHaveBeenCalled();
  });

  it('does not hand on a year of more than four digits', () => {
    const { onChange } = renderField();

    type('20260-07-01T12:30');

    expect(onChange).toHaveBeenLastCalledWith({
      utc: null,
      problem: 'Enter a full date and time',
    });
  });

  it.each([
    ['9999-12-31T23:30', 'America/New_York'],
    ['0001-01-01T00:00', 'Asia/Tokyo'],
  ])('asks for another year when %s is typed in %s', (local, timeZone) => {
    const { onChange } = renderField(EMPTY, timeZone);

    type(local);

    expect(onChange).toHaveBeenLastCalledWith({ utc: null, problem: OUTSIDE_YEARS });
    expect(input()).toHaveValue(local);
    expect(input()).toHaveAccessibleDescription(OUTSIDE_YEARS);

    type('2026-07-01T12:30');
    expect(onChange.mock.lastCall?.[0].problem).toBeNull();
    expect(input()).toHaveAttribute('aria-invalid', 'false');
  });

  it.each([
    ['0001-01-01T00:00:00Z', 'America/New_York'],
    ['9999-12-31T23:30:00Z', 'Asia/Tokyo'],
    ['0000-07-01T12:30:00Z', 'America/New_York'],
  ])('shows and reports once that the given moment %s cannot be shown in %s', (utc, timeZone) => {
    const { onChange } = renderField({ utc, problem: null }, timeZone);

    expect(input()).toHaveValue('');
    expect(input()).toHaveAccessibleDescription(OUTSIDE_YEARS);
    fireEvent.blur(input());
    expect(onChange.mock.calls).toEqual([[{ utc: null, problem: OUTSIDE_YEARS }]]);
  });

  it('reports a given moment it cannot show once to a form that keeps it', () => {
    const onChange = vi.fn<(value: AirportTimeValue) => void>();
    // A new function each time, as a form that writes it in place gives.
    const field = () => (
      <AirportTimeField
        id="arrival"
        label="Arrival"
        timeZone="America/New_York"
        value={{ utc: '0001-01-01T00:00:00Z', problem: null }}
        onChange={(value) => onChange(value)}
      />
    );
    const { rerender } = render(field(), { wrapper: AppTheme });
    rerender(field());

    expect(onChange).toHaveBeenCalledTimes(1);
  });

  it.each(['2026-02-30T10:00:00Z', 'tomorrow'])(
    'does not hide that the given value "%s" is no moment',
    (utc) => {
      // React also logs an error thrown while rendering.
      vi.spyOn(console, 'error').mockImplementation(() => undefined);

      expect(() => renderField({ utc, problem: null })).toThrow(RangeError);
    },
  );

  it('shows the problem of a given moment before its own reason', () => {
    const problem = 'Enter the arrival time.';
    const { onChange } = renderField({ utc: '0001-01-01T00:00:00Z', problem });

    expect(input()).toHaveValue('');
    expect(input()).toHaveAccessibleDescription(problem);
    expect(onChange.mock.calls).toEqual([[{ utc: null, problem }]]);
  });

  // The input has no seconds, and without them the time falls before the year 1 in UTC.
  it('shows a given moment whose time to the minute cannot be converted back', () => {
    renderField({ utc: '0001-01-01T00:00:00Z', problem: null }, 'Asia/Tokyo');

    expect(input()).toHaveValue('0001-01-01T09:18');
    expect(input()).toHaveAttribute('aria-invalid', 'false');
  });

  it('works with the keyboard alone and passes axe', async () => {
    const user = userEvent.setup();
    const { onChange, container } = renderField();

    await user.tab();
    expect(input()).toHaveFocus();
    await user.keyboard('2026-11-01T01:30');
    await expect(findAxeViolations(container)).resolves.toEqual([]);

    await user.tab();
    expect(radio('UTC-04:00')).toHaveFocus();
    await user.keyboard(' ');
    expect(onChange).toHaveBeenLastCalledWith({ utc: '2026-11-01T05:30:00Z', problem: null });
    await user.keyboard('{ArrowRight}');
    expect(onChange).toHaveBeenLastCalledWith({ utc: '2026-11-01T06:30:00Z', problem: null });
    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });
});
