import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';

import { findAxeViolations } from '../../shared/testing/axe';
import { areaTreeResponse } from '../../shared/testing/parking';
import { renderThemed } from '../../shared/testing/render';
import { AreaTree } from './AreaTree';

const [apron] = areaTreeResponse.data;
const [rowA] = apron.children;

// A main apron holding an open row and a closed hangar, which holds an area that is open itself.
const areas = [
  {
    ...apron,
    children: [
      rowA,
      {
        ...rowA,
        code: 'HANGAR',
        name: 'Hangar',
        active: false,
        open: false,
        children: [
          {
            ...rowA,
            code: 'BAY_1',
            parentAreaCode: 'HANGAR',
            name: 'Bay 1',
            active: true,
            open: false,
          },
        ],
      },
    ],
  },
];

function renderTree(selected: string | null = null) {
  const user = userEvent.setup();
  const onSelect = vi.fn();
  const view = renderThemed(<AreaTree areas={areas} selected={selected} onSelect={onSelect} />);
  return { user, onSelect, ...view };
}

const areaButton = (name: string) => screen.getByRole('button', { name: new RegExp(`^${name}`) });
const toggle = (name: string) => screen.getByRole('button', { name: `Sub-areas of ${name}` });

describe('AreaTree', () => {
  it('lists each area inside its parent, after an entry for all areas', async () => {
    const { container } = renderTree();

    const itemOf = (name: string) => areaButton(name).closest('li');
    expect(itemOf('Main apron')).toContainElement(areaButton('Row A'));
    expect(itemOf('Main apron')).toContainElement(areaButton('Hangar'));
    expect(itemOf('Hangar')).toContainElement(areaButton('Bay 1'));
    expect(itemOf('Row A')).not.toContainElement(screen.queryByText('Hangar'));
    expect(screen.getAllByRole('button')[0]).toHaveTextContent('All areas');
    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });

  it('marks a closed area and an area inside it in different words', () => {
    renderTree();

    expect(areaButton('Hangar')).toHaveTextContent('Closed');
    expect(areaButton('Hangar')).not.toHaveTextContent('Not available');
    expect(areaButton('Bay 1')).toHaveTextContent('Not available');
    expect(areaButton('Bay 1')).not.toHaveTextContent('Closed');
    expect(areaButton('Row A')).toHaveTextContent(/^Row A$/);
  });

  it('closes and opens the sub-areas of an area, keeping the levels below as they were', async () => {
    const { user } = renderTree();

    expect(toggle('Main apron')).toHaveAttribute('aria-expanded', 'true');
    expect(screen.queryByRole('button', { name: 'Sub-areas of Row A' })).not.toBeInTheDocument();

    await user.click(toggle('Hangar'));
    expect(toggle('Hangar')).toHaveAttribute('aria-expanded', 'false');
    expect(screen.queryByText('Bay 1')).not.toBeInTheDocument();

    await user.click(toggle('Main apron'));
    expect(toggle('Main apron')).toHaveAttribute('aria-expanded', 'false');
    expect(screen.queryByText('Row A')).not.toBeInTheDocument();

    await user.click(toggle('Main apron'));
    expect(screen.getByText('Row A')).toBeInTheDocument();
    expect(toggle('Hangar')).toHaveAttribute('aria-expanded', 'false');

    await user.click(toggle('Hangar'));
    expect(screen.getByText('Bay 1')).toBeInTheDocument();
  });

  it('reaches and chooses every area with Tab and Enter', async () => {
    const { user, onSelect } = renderTree();

    const stops = [
      areaButton('All areas'),
      toggle('Main apron'),
      areaButton('Main apron'),
      areaButton('Row A'),
      toggle('Hangar'),
      areaButton('Hangar'),
      areaButton('Bay 1'),
    ];
    for (const stop of stops) {
      await user.tab();
      expect(stop).toHaveFocus();
      if (!stop.hasAttribute('aria-expanded')) {
        await user.keyboard('{Enter}');
      }
    }

    expect(onSelect.mock.calls).toEqual([[null], ['APRON-1'], ['ROW_A'], ['HANGAR'], ['BAY_1']]);
  });

  it('marks only the chosen area as current', () => {
    renderTree('ROW_A');

    expect(areaButton('Row A')).toHaveAttribute('aria-current', 'true');
    expect(areaButton('All areas')).not.toHaveAttribute('aria-current');
    expect(areaButton('Main apron')).not.toHaveAttribute('aria-current');
  });

  it('marks All areas as current when no area is chosen', () => {
    renderTree();

    expect(areaButton('All areas')).toHaveAttribute('aria-current', 'true');
    expect(areaButton('Row A')).not.toHaveAttribute('aria-current');
  });
});
