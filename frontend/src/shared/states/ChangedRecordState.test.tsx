import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';

import { ChangedRecordState } from '../index';
import { findAxeViolations } from '../testing/axe';
import { renderAfterAction, renderThemed } from '../testing/render';

const changes = [
  { label: 'Tail number', opened: 'N100AB', current: 'N200CD', typed: 'N300EF' },
  { label: 'Notes', opened: '', current: 'Needs fuel', typed: '' },
];

function notice({ saving = false, onSaveAnyway = () => {}, onTakeNew = () => {} } = {}) {
  return (
    <ChangedRecordState
      changes={changes}
      saving={saving}
      onSaveAnyway={onSaveAnyway}
      onTakeNew={onTakeNew}
    />
  );
}

const cellsOf = (field: string) =>
  within(screen.getByRole('row', { name: new RegExp(`^${field}`) }))
    .getAllByRole('cell')
    .map((cell) => cell.textContent);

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

  it('disables both buttons while saving', () => {
    renderThemed(notice({ saving: true }));

    expect(screen.getByRole('button', { name: 'Save anyway' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Take the new version' })).toBeDisabled();
  });

  it('passes the axe check', async () => {
    const { container } = renderThemed(notice());
    await screen.findByText(/Nothing has been saved yet/);

    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });
});
