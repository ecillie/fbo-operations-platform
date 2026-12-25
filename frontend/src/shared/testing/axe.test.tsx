import Button from '@mui/material/Button';
import { render, screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';

import { findAxeViolations } from './axe';

describe('findAxeViolations', () => {
  it('finds no violations in a named Material UI button', async () => {
    const { container } = render(<Button>Save</Button>);

    expect(screen.getByRole('button', { name: 'Save' })).toBeInTheDocument();
    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });

  it('reports a button without an accessible name', async () => {
    const { container } = render(<Button />);

    const violations = await findAxeViolations(container);

    expect(violations.map((violation) => violation.id)).toContain('button-name');
  });
});
