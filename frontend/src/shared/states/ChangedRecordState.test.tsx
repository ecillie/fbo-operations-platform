import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';

import { AppTheme, ChangedRecordState } from '../index';
import { findAxeViolations } from '../testing/axe';
import { renderAfterAction, renderThemed } from '../testing/render';

const changes = [
  { label: 'Tail number', opened: 'N100AB', current: 'N200CD', typed: 'N300EF' },
  { label: 'Notes', opened: '', current: 'Needs fuel', typed: '' },
];

function notice({
  shown = changes,
  saving = false,
  onSaveAnyway = () => {},
  onTakeNew = () => {},
} = {}) {
  return (
    <ChangedRecordState
      changes={shown}
      saving={saving}
      onSaveAnyway={onSaveAnyway}
      onTakeNew={onTakeNew}
    />
  );
}

const cellsIn = (row: HTMLElement) =>
  within(row)
    .getAllByRole('cell')
    .map((cell) => cell.textContent);

const cellsOf = (field: string) =>
  cellsIn(screen.getByRole('row', { name: new RegExp(`^${field}`) }));

const changedRows = () => screen.getAllByRole('row').slice(1).map(cellsIn);

describe('ChangedRecordState', () => {
  it('lists each changed field with its opened, current and typed value', () => {
    renderThemed(notice());

    expect(screen.getAllByRole('columnheader').map((header) => header.textContent)).toEqual([
      'Field',
      'When you opened the form',
      'Now',
      'You typed',
    ]);
    expect(cellsOf('Tail number')).toEqual(['Tail number', 'N100AB', 'N200CD', 'N300EF']);
    expect(cellsOf('Notes')).toEqual(['Notes', 'Empty', 'Needs fuel', 'Empty']);
  });

  it('keeps a row for each of two fields with the same label, also when the changes differ', () => {
    const sameLabel = [
      { label: 'Phone', opened: '1', current: '2', typed: '3' },
      { label: 'Phone', opened: '4', current: '5', typed: '6' },
    ];
    // The wrapper stays over the rerender, so that the second list updates the table in place.
    const { rerender } = render(notice({ shown: [...changes, ...sameLabel] }), {
      wrapper: AppTheme,
    });

    expect(changedRows().slice(2)).toEqual([
      ['Phone', '1', '2', '3'],
      ['Phone', '4', '5', '6'],
    ]);

    rerender(notice({ shown: sameLabel }));

    expect(changedRows()).toEqual([
      ['Phone', '1', '2', '3'],
      ['Phone', '4', '5', '6'],
    ]);
  });

  it('shows a value of only spaces as Empty and any other value unchanged', () => {
    renderThemed(
      notice({
        shown: [{ label: 'Notes', opened: '   ', current: ' \n\t', typed: ' Call first ' }],
      }),
    );

    expect(cellsOf('Notes')).toEqual(['Notes', 'Empty', 'Empty', ' Call first ']);
  });

  it('announces only that the record changed and nothing is saved, without taking focus', async () => {
    const { user, show } = renderAfterAction(notice(), 'Save');
    await user.tab();

    show();
    const region = screen.getByRole('status');

    expect(region).toBeEmptyDOMElement();
    await waitFor(() =>
      expect(region).toHaveTextContent(
        /^Someone else changed this record\. Nothing has been saved yet\.$/,
      ),
    );
    expect(region).not.toContainElement(screen.getByRole('table'));
    expect(region).not.toContainElement(screen.getByRole('button', { name: 'Save anyway' }));
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Save' })).toHaveFocus();
  });

  it('saves or takes the new version only when the person presses that button', async () => {
    const user = userEvent.setup();
    const onSaveAnyway = vi.fn();
    const onTakeNew = vi.fn();
    renderThemed(notice({ onSaveAnyway, onTakeNew }));

    expect(onSaveAnyway).not.toHaveBeenCalled();
    expect(onTakeNew).not.toHaveBeenCalled();

    await user.click(screen.getByRole('button', { name: 'Save anyway' }));
    expect(onSaveAnyway).toHaveBeenCalledOnce();
    expect(onTakeNew).not.toHaveBeenCalled();

    await user.click(screen.getByRole('button', { name: 'Take the new version' }));
    expect(onTakeNew).toHaveBeenCalledOnce();
    expect(onSaveAnyway).toHaveBeenCalledOnce();
  });

  it('keeps the focus on either button when a save starts, and ignores both', async () => {
    const user = userEvent.setup();
    const onSaveAnyway = vi.fn();
    const onTakeNew = vi.fn();
    const { rerender } = render(notice({ onSaveAnyway, onTakeNew }), { wrapper: AppTheme });

    for (const name of ['Save anyway', 'Take the new version']) {
      rerender(notice({ onSaveAnyway, onTakeNew }));
      const button = screen.getByRole('button', { name });
      await user.tab();
      expect(button).toHaveFocus();
      expect(button).toHaveAttribute('aria-disabled', 'false');

      rerender(notice({ onSaveAnyway, onTakeNew, saving: true }));
      expect(button).toHaveAttribute('aria-disabled', 'true');
      await user.keyboard('{Enter} ');
      await user.click(button);
      expect(button).toHaveFocus();
    }

    expect(onSaveAnyway).not.toHaveBeenCalled();
    expect(onTakeNew).not.toHaveBeenCalled();
  });

  it('passes the axe check', async () => {
    const { container } = renderThemed(notice());
    await screen.findByText(/Nothing has been saved yet/);

    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });
});
