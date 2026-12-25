import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';

import { AppTheme, DataTable, type DataTableColumn } from '../index';
import { findAxeViolations } from '../testing/axe';

type Spot = { code: string; length: number };

const columns: DataTableColumn<Spot>[] = [
  { id: 'code', header: 'Spot', render: (spot) => spot.code },
  { id: 'length', header: 'Length', align: 'right', render: (spot) => `${spot.length} m` },
];

function renderTable(rows: Spot[]) {
  return render(
    <AppTheme>
      <main>
        <DataTable
          caption="Ramp spots"
          columns={columns}
          rows={rows}
          rowKey={(spot) => spot.code}
        />
      </main>
    </AppTheme>,
  );
}

describe('DataTable', () => {
  it('has a caption and column headers and passes the axe check', async () => {
    const { container } = renderTable([
      { code: 'A1', length: 20 },
      { code: 'A2', length: 35 },
    ]);

    const table = screen.getByRole('table', { name: 'Ramp spots' });
    const headers = within(table).getAllByRole('columnheader');
    expect(headers.map((header) => header.textContent)).toEqual(['Spot', 'Length']);
    const cells = within(table).getAllByRole('cell');
    expect(cells.map((cell) => cell.textContent)).toEqual(['A1', '20 m', 'A2', '35 m']);
    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });

  it('right-aligns the header and cells of a right-aligned column only', () => {
    renderTable([{ code: 'A1', length: 20 }]);

    const rightAligned = { textAlign: 'right' };
    expect(screen.getByRole('columnheader', { name: 'Length' })).toHaveStyle(rightAligned);
    expect(screen.getByRole('cell', { name: '20 m' })).toHaveStyle(rightAligned);
    expect(screen.getByRole('columnheader', { name: 'Spot' })).not.toHaveStyle(rightAligned);
    expect(screen.getByRole('cell', { name: 'A1' })).not.toHaveStyle(rightAligned);
  });

  // jsdom does no layout, so this checks what lets a browser scroll the region by keyboard.
  it('scrolls inside a named region that the keyboard can reach', async () => {
    const user = userEvent.setup();
    renderTable([{ code: 'A1', length: 20 }]);

    const region = screen.getByRole('region', { name: 'Ramp spots' });
    expect(region).toContainElement(screen.getByRole('table'));
    expect(region).toHaveStyle({ overflowX: 'auto' });
    await user.tab();
    expect(region).toHaveFocus();
  });

  it('keeps the column headers when there are no rows', async () => {
    const { container } = renderTable([]);

    expect(screen.getAllByRole('columnheader')).toHaveLength(2);
    expect(screen.queryByRole('cell')).not.toBeInTheDocument();
    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });
});
