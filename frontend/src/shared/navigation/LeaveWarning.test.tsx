import TextField from '@mui/material/TextField';
import { render, screen, waitForElementToBeRemoved } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { createMemoryRouter, Link, RouterProvider } from 'react-router';
import { describe, expect, it } from 'vitest';

import { AppTheme, LeaveWarning } from '../index';
import { findAxeViolations } from '../testing/axe';

const message = 'The last action has no result yet.';

function page(when: boolean) {
  return (
    <AppTheme>
      <main>
        <TextField label="Note" />
        <Link to="/other">Other page</Link>
        <LeaveWarning when={when} message={message} />
      </main>
    </AppTheme>
  );
}

function renderPage(when: boolean) {
  const user = userEvent.setup();
  const router = createMemoryRouter([
    { path: '/', element: page(when) },
    { path: '/other', element: <h1>Other</h1> },
  ]);
  const view = render(<RouterProvider router={router} />);
  return { user, router, ...view };
}

async function followLink() {
  const rendered = renderPage(true);
  await rendered.user.type(screen.getByRole('textbox', { name: 'Note' }), 'Fuel at noon');
  await rendered.user.click(screen.getByRole('link', { name: 'Other page' }));
  return { ...rendered, dialog: screen.getByRole('dialog') };
}

// A browser shows its own warning when the event's default action is prevented.
function unloadIsHeld() {
  return !window.dispatchEvent(new Event('beforeunload', { cancelable: true }));
}

describe('LeaveWarning', () => {
  it('asks in its own dialog when a link is followed, and passes the axe check', async () => {
    const { router, dialog } = await followLink();

    expect(dialog).toHaveAccessibleName('Leave this page?');
    expect(dialog).toHaveTextContent(message);
    expect(router.state.location.pathname).toBe('/');
    await expect(findAxeViolations(document.body)).resolves.toEqual([]);
  });

  it.each(['Stay', 'Close', 'Escape', 'the backdrop'])(
    'keeps the page and what is on it after %s',
    async (control) => {
      const { user, router, dialog } = await followLink();

      if (control === 'Escape') {
        await user.keyboard('{Escape}');
      } else if (control === 'the backdrop') {
        // The backdrop has no role; a click on the dialog's container counts as one on it.
        await user.click(dialog.parentElement!);
      } else {
        await user.click(screen.getByRole('button', { name: control }));
      }

      await waitForElementToBeRemoved(dialog);
      expect(router.state.location.pathname).toBe('/');
      expect(screen.getByRole('textbox', { name: 'Note' })).toHaveValue('Fuel at noon');
    },
  );

  it('leaves the page after Leave', async () => {
    const { user } = await followLink();

    await user.click(screen.getByRole('button', { name: 'Leave' }));

    expect(await screen.findByRole('heading', { name: 'Other' })).toBeInTheDocument();
  });

  it('triggers the browser warning on reload or tab close only while on and mounted', () => {
    const { unmount } = renderPage(true);
    expect(unloadIsHeld()).toBe(true);

    unmount();

    expect(unloadIsHeld()).toBe(false);
  });

  it('asks nothing while off', async () => {
    const { user } = renderPage(false);
    expect(unloadIsHeld()).toBe(false);

    await user.click(screen.getByRole('link', { name: 'Other page' }));

    expect(await screen.findByRole('heading', { name: 'Other' })).toBeInTheDocument();
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });
});
