import { render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';

import { CapabilitiesProvider, useCan } from './capabilities';

function FuelAction() {
  const can = useCan();
  return can('FUEL_WRITE') ? <button>Record fuel</button> : <p>Read only</p>;
}

describe('useCan', () => {
  it('follows the provided capabilities as they change', () => {
    const { rerender } = render(
      <CapabilitiesProvider capabilities={['FUEL_READ']}>
        <FuelAction />
      </CapabilitiesProvider>,
    );
    expect(screen.queryByRole('button')).not.toBeInTheDocument();

    rerender(
      <CapabilitiesProvider capabilities={['FUEL_READ', 'FUEL_WRITE']}>
        <FuelAction />
      </CapabilitiesProvider>,
    );

    expect(screen.getByRole('button', { name: 'Record fuel' })).toBeInTheDocument();
  });

  it('refuses to answer without a provider', () => {
    vi.spyOn(console, 'error').mockImplementation(() => {});

    expect(() => render(<FuelAction />)).toThrow('useCan needs a CapabilitiesProvider above it');

    vi.restoreAllMocks();
  });
});
