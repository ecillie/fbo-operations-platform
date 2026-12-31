import Button from '@mui/material/Button';
import MenuItem from '@mui/material/MenuItem';
import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { type FormEvent, StrictMode, useState } from 'react';
import { describe, expect, it } from 'vitest';

import { AppTheme, ErrorSummary, type FormError, FormField } from '../index';
import { findAxeViolations } from '../testing/axe';

function ArrivalForm() {
  const [tail, setTail] = useState('');
  const [errors, setErrors] = useState<FormError[]>([]);
  const [attempt, setAttempt] = useState(0);
  const errorFor = (fieldId: string) => errors.find((error) => error.fieldId === fieldId)?.message;

  function submit(event: FormEvent) {
    event.preventDefault();
    setErrors([
      ...(tail ? [] : [{ fieldId: 'tail', message: 'Enter a tail number' }]),
      { fieldId: 'spot', message: 'Choose a spot' },
      { message: 'The ramp is closed' },
    ]);
    setAttempt((previous) => previous + 1);
  }

  return (
    <AppTheme>
      <main>
        <form noValidate onSubmit={submit}>
          <ErrorSummary errors={errors} attempt={attempt} />
          <FormField
            id="tail"
            label="Tail number"
            helperText="As painted on the aircraft"
            value={tail}
            onChange={(event) => setTail(event.target.value)}
            error={errorFor('tail')}
          />
          <FormField
            id="spot"
            label="Spot"
            select
            defaultValue=""
            slotProps={{ select: { displayEmpty: true } }}
            error={errorFor('spot')}
          >
            <MenuItem value="">No spot yet</MenuItem>
            <MenuItem value="a1">A1</MenuItem>
          </FormField>
          <Button type="submit">Save</Button>
        </form>
      </main>
    </AppTheme>
  );
}

async function submitForm() {
  const user = userEvent.setup();
  const view = render(<ArrivalForm />);
  await user.click(screen.getByRole('button', { name: 'Save' }));
  return { user, ...view };
}

const summary = () => screen.getByRole('alert', { name: 'There is a problem' });
const tailField = () => screen.getByRole('textbox', { name: 'Tail number' });
const spotField = () => screen.getByRole('combobox', { name: /Spot/ });

describe('form errors', () => {
  it('shows no summary before a submission', () => {
    render(<ArrivalForm />);

    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    expect(tailField()).toHaveAccessibleDescription('As painted on the aircraft');
    expect(document.body).toHaveFocus();
  });

  it('moves focus to a summary listing every problem', async () => {
    await submitForm();

    expect(summary()).toHaveFocus();
    const entries = within(summary()).getAllByRole('listitem');
    expect(entries.map((entry) => entry.textContent)).toEqual([
      'Enter a tail number',
      'Choose a spot',
      'The ramp is closed',
    ]);
    // A problem with no field of its own has nowhere to link to.
    expect(within(summary()).getAllByRole('link')).toHaveLength(2);
  });

  it('moves focus from a summary entry to its field', async () => {
    const { user } = await submitForm();

    await user.click(screen.getByRole('link', { name: 'Enter a tail number' }));
    expect(tailField()).toHaveFocus();

    screen.getByRole('link', { name: 'Choose a spot' }).focus();
    await user.keyboard('{Enter}');
    expect(spotField()).toHaveFocus();
  });

  it('announces each field error and keeps the label visible', async () => {
    await submitForm();

    for (const [field, message] of [
      [tailField(), 'Enter a tail number'],
      [spotField(), 'Choose a spot'],
    ] as const) {
      expect(field).toHaveAttribute('aria-invalid', 'true');
      expect(field).toHaveAccessibleDescription(message);
    }
    expect(screen.getByText('Tail number', { selector: 'label' })).toBeVisible();
    // A select's label is a div, tied to the field by aria-labelledby.
    expect(screen.getByText('Spot', { selector: 'div' })).toBeVisible();
  });

  it('leaves focus in the field while typing and returns it on the next submission', async () => {
    const { user, container } = await submitForm();

    await user.type(tailField(), 'N1');
    expect(tailField()).toHaveFocus();

    await user.click(screen.getByRole('button', { name: 'Save' }));
    expect(summary()).toHaveFocus();
    expect(tailField()).not.toHaveAttribute('aria-invalid', 'true');
    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });
});

describe('error summary focus', () => {
  // With no attempt the summary is not mounted, so focus can be placed elsewhere first.
  function Page({ attempt }: { attempt?: number }) {
    return (
      <>
        <input aria-label="Search" />
        {attempt === undefined ? null : (
          <ErrorSummary errors={[{ message: 'The ramp is closed' }]} attempt={attempt} />
        )}
      </>
    );
  }
  const searchField = () => screen.getByRole('textbox', { name: 'Search' });

  it('takes focus only once a submission raises the attempt', () => {
    const { rerender } = render(<Page />, { wrapper: StrictMode });
    searchField().focus();

    rerender(<Page attempt={0} />);
    expect(summary()).toBeInTheDocument();
    expect(searchField()).toHaveFocus();

    rerender(<Page attempt={1} />);
    expect(summary()).toHaveFocus();
  });

  it('takes focus when first mounted after a submission', () => {
    render(<Page attempt={2} />, { wrapper: StrictMode });

    expect(summary()).toHaveFocus();
  });
});

describe('form field slot props', () => {
  it("keeps the caller's select options and the field's id", () => {
    render(<ArrivalForm />);

    expect(spotField()).toHaveTextContent('No spot yet');
    expect(spotField()).toHaveAttribute('id', 'spot');
  });

  it("keeps a caller's input label function on a date field", () => {
    render(
      <FormField
        id="eta"
        label="Arrival date"
        type="date"
        slotProps={{ inputLabel: () => ({ title: 'Local time' }) }}
      />,
    );

    const label = screen.getByText('Arrival date', { selector: 'label' });
    expect(label).toHaveAttribute('title', 'Local time');
    expect(label).toHaveAttribute('data-shrink', 'true');
  });

  it('shrinks an empty date label but leaves a text label resting', () => {
    render(
      <>
        <FormField
          id="eta"
          label="Arrival date"
          type="date"
          slotProps={{ inputLabel: { title: 'Local time' } }}
        />
        <FormField id="tail" label="Tail number" />
      </>,
    );

    const dateLabel = screen.getByText('Arrival date', { selector: 'label' });
    expect(dateLabel).toHaveAttribute('data-shrink', 'true');
    expect(dateLabel).toHaveAttribute('title', 'Local time');
    expect(screen.getByText('Tail number', { selector: 'label' })).toHaveAttribute(
      'data-shrink',
      'false',
    );
  });
});
