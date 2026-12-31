import Button from '@mui/material/Button';
import TextField from '@mui/material/TextField';
import { render, screen, waitForElementToBeRemoved } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { useState } from 'react';
import { describe, expect, it } from 'vitest';

import { AppDialog, AppTheme } from '../index';
import { findAxeViolations } from '../testing/axe';

function ReleaseSpot() {
  const [open, setOpen] = useState(false);

  return (
    <AppTheme>
      <main>
        <Button onClick={() => setOpen(true)}>Release spot</Button>
        <Button>Another control</Button>
        <AppDialog
          open={open}
          title="Release spot A1"
          onClose={() => setOpen(false)}
          actions={<Button onClick={() => setOpen(false)}>Confirm</Button>}
        >
          <TextField label="Reason" />
        </AppDialog>
      </main>
    </AppTheme>
  );
}

async function openDialog() {
  const user = userEvent.setup();
  render(<ReleaseSpot />);
  const opener = screen.getByRole('button', { name: 'Release spot' });
  await user.click(opener);
  return { user, opener, dialog: screen.getByRole('dialog') };
}

describe('AppDialog', () => {
  it('is named by its title and passes the axe check', async () => {
    const { dialog } = await openDialog();

    expect(dialog).toHaveAccessibleName('Release spot A1');
    // The dialog is portaled outside the render container.
    await expect(findAxeViolations(document.body)).resolves.toEqual([]);
  });

  it('keeps keyboard focus inside while open', async () => {
    const { user, dialog } = await openDialog();
    const close = screen.getByRole('button', { name: 'Close' });
    const reason = screen.getByRole('textbox', { name: 'Reason' });
    const confirm = screen.getByRole('button', { name: 'Confirm' });
    expect(dialog).toContainElement(document.activeElement as HTMLElement);

    // Past the last control and back past the first one, so that both ends wrap.
    for (const control of [close, reason, confirm, close]) {
      await user.tab();
      expect(control).toHaveFocus();
    }
    for (const control of [confirm, reason]) {
      await user.tab({ shift: true });
      expect(control).toHaveFocus();
    }
  });

  it.each([
    ['Escape', '{Escape}'],
    ['the close control', null],
  ])('returns focus to the opener when closed by %s', async (_, keys) => {
    const { user, opener, dialog } = await openDialog();

    if (keys) {
      await user.keyboard(keys);
    } else {
      await user.click(screen.getByRole('button', { name: 'Close' }));
    }

    await waitForElementToBeRemoved(dialog);
    expect(opener).toHaveFocus();
  });
});
