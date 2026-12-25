import Button from '@mui/material/Button';
import { render, screen } from '@testing-library/react';
import type { ReactNode } from 'react';
import { describe, expect, it } from 'vitest';

import { AppTheme, PageLayout, StatusChip, type StatusTone } from '../index';
import { findAxeViolations } from '../testing/axe';

function renderThemed(content: ReactNode) {
  return render(
    <AppTheme>
      <main>{content}</main>
    </AppTheme>,
  );
}

describe('PageLayout', () => {
  it('has one focusable level-one heading, a description and wrapping actions', async () => {
    const { container } = renderThemed(
      <PageLayout
        title="Parking"
        description="Spots on the ramp."
        actions={<Button>Add spot</Button>}
      >
        <p>Content</p>
      </PageLayout>,
    );

    const headings = screen.getAllByRole('heading', { level: 1 });
    expect(headings).toHaveLength(1);
    expect(headings[0]).toHaveTextContent('Parking');
    expect(headings[0]).toHaveAttribute('tabindex', '-1');
    expect(document.title).toBe('Parking - FBO Manager');
    expect(screen.getByText('Spots on the ramp.')).toBeInTheDocument();
    expect(screen.getByText('Content')).toBeInTheDocument();

    const actions = screen.getByRole('button', { name: 'Add spot' }).parentElement;
    expect(actions).toHaveStyle({ flexWrap: 'wrap' });
    expect(actions?.parentElement).toHaveStyle({ flexWrap: 'wrap' });
    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });

  it('needs neither a description nor actions', async () => {
    const { container } = renderThemed(
      <PageLayout title="Fuel">
        <p>Content</p>
      </PageLayout>,
    );

    expect(screen.getByRole('heading', { level: 1, name: 'Fuel' })).toBeInTheDocument();
    expect(screen.queryByRole('button')).not.toBeInTheDocument();
    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });
});

describe('StatusChip', () => {
  it('states each status in text and passes the axe check', async () => {
    const tones: StatusTone[] = ['neutral', 'info', 'success', 'warning', 'error'];
    const { container } = renderThemed(
      tones.map((tone) => <StatusChip key={tone} label={`Status ${tone}`} tone={tone} />),
    );

    for (const tone of tones) {
      expect(screen.getByText(`Status ${tone}`)).toBeInTheDocument();
    }
    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });
});
