import { QueryClientProvider } from '@tanstack/react-query';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { createMemoryRouter, RouterProvider, useParams } from 'react-router';
import { describe, expect, it, vi } from 'vitest';

import { createApiClient, createQueryClient } from '../../api';
import { AppTheme } from '../../shared';
import { findAxeViolations } from '../../shared/testing/axe';
import { areaResponse, areaTreeResponse, spotResponse } from '../../shared/testing/parking';
import { contractHandler, networkFailureHandler, server } from '../../shared/testing/server';
import { NewAreaPage } from './NewAreaPage';
import { NewSpotPage } from './NewSpotPage';

const pages = [
  {
    noun: 'area',
    Page: NewAreaPage,
    base: '/parking/areas',
    api: '/api/v1/parking-areas',
    created: areaResponse,
  },
  {
    noun: 'spot',
    Page: NewSpotPage,
    base: '/parking/spots',
    api: '/api/v1/parking-spots',
    created: spotResponse,
  },
];

const refusal = (code: string) => ({
  error: { status: 409, code, message: 'No.', retryable: false, ...areaTreeResponse.meta },
});

function Record() {
  return <h1>Record {useParams().code}</h1>;
}

describe.each(pages)('New $noun page', ({ noun, Page, base, api, created }) => {
  async function show() {
    server.use(contractHandler('/api/v1/parking-areas', 'get', 200, areaTreeResponse));
    const client = createApiClient({
      session: { getCsrfToken: () => 'a'.repeat(64), onRefused: vi.fn() },
    });
    const router = createMemoryRouter(
      [
        { path: `${base}/new`, element: <Page client={client} /> },
        { path: `${base}/:code`, element: <Record /> },
      ],
      { initialEntries: [`${base}/new`] },
    );
    const user = userEvent.setup();
    const view = render(
      <AppTheme>
        <QueryClientProvider client={createQueryClient()}>
          <main>
            <RouterProvider router={router} />
          </main>
        </QueryClientProvider>
      </AppTheme>,
    );
    await screen.findByRole('textbox', { name: /^Code/ });
    return { ...view, router, user };
  }

  const field = (name: RegExp) => screen.getByRole('textbox', { name });

  async function send() {
    const view = await show();
    const { user } = view;
    await user.type(field(/^Code/), ' new-1 ');
    if (noun === 'spot') {
      await user.click(screen.getByRole('combobox', { name: /^Area/ }));
      await user.click(screen.getByRole('option', { name: 'Main apron' }));
    }
    await user.type(field(/^Name/), 'Stand one');
    await user.click(screen.getByRole('button', { name: /Save/ }));
    return view;
  }

  it('passes the axe check', async () => {
    const { container } = await show();

    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });

  it('opens the page of the record the server confirmed, without asking to leave', async () => {
    server.use(contractHandler(api, 'post', 201, created));
    const { router } = await send();

    expect(
      await screen.findByRole('heading', { name: `Record ${created.data.code}` }),
    ).toBeInTheDocument();
    expect(router.state.location.pathname).toBe(`${base}/${created.data.code}`);
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });

  it('keeps the typed values when the code or the name is used', async () => {
    server.use(contractHandler(api, 'post', 409, refusal('PARKING_CONFLICT')));
    await send();

    expect(await screen.findByRole('alert', { name: 'There is a problem' })).toHaveTextContent(
      'The code or the name is already used.',
    );
    expect(field(/^Code/)).toHaveValue(' new-1 ');
    expect(field(/^Name/)).toHaveValue('Stand one');
  });

  it('says after a lost answer that the record may exist, and links to it', async () => {
    server.use(networkFailureHandler(api, 'post'));
    const { user, container } = await send();

    expect(await screen.findByText(/may or may not have happened/)).toBeInTheDocument();
    expect(screen.getByText(`The ${noun} NEW-1 may already exist.`)).toBeInTheDocument();
    expect(screen.queryByText(/Nothing was saved/)).not.toBeInTheDocument();
    const link = screen.getByRole('link', { name: `Look for ${noun} NEW-1` });
    expect(link).toHaveAttribute('href', `${base}/NEW-1`);
    expect(screen.queryByRole('button', { name: /Retry|Discard/ })).not.toBeInTheDocument();
    await expect(findAxeViolations(container)).resolves.toEqual([]);

    await user.click(link);

    expect(screen.getByRole('dialog', { name: 'Leave this page?' })).toBeInTheDocument();
  });

  it('says that nothing was saved after a concurrent change', async () => {
    server.use(contractHandler(api, 'post', 409, refusal('CONCURRENT_MODIFICATION')));
    await send();

    expect(
      await screen.findByText('Nothing was saved. You can send the form again.'),
    ).toBeInTheDocument();
    expect(field(/^Name/)).toHaveValue('Stand one');
  });
});
