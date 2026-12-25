import { render, screen } from '@testing-library/react';
import { createMemoryRouter } from 'react-router';
import { RouterProvider } from 'react-router/dom';
import { describe, expect, it } from 'vitest';
import { routes } from './router';

describe('routes', () => {
  it('renders the placeholder page at the root path', () => {
    render(<RouterProvider router={createMemoryRouter(routes, { initialEntries: ['/'] })} />);

    expect(screen.getByRole('heading', { level: 1, name: 'FBO Manager' })).toBeInTheDocument();
  });
});
