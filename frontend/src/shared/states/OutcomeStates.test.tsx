import Button from '@mui/material/Button';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { ReactNode } from 'react';
import { describe, expect, it, vi } from 'vitest';

import { AppTheme, ConflictState, StaleDataState, UnknownOutcomeState } from '../index';
import { findAxeViolations } from '../testing/axe';

function renderThemed(state: ReactNode) {
  return render(
    <AppTheme>
      <main>{state}</main>
    </AppTheme>,
  );
}

// Renders the state only after a button press, as when a request settles.
function renderAfterAction(state: ReactNode) {
  const user = userEvent.setup();
  const view = (shown: boolean) => (
    <AppTheme>
      <main>
        <Button>Save</Button>
        {shown && state}
      </main>
    </AppTheme>
  );
  const { rerender } = render(view(false));
  return { user, show: () => rerender(view(true)) };
}

describe('ConflictState', () => {
  it('fills its empty live region with the unsaved change without taking focus', async () => {
    const { user, show } = renderAfterAction(<ConflictState onReload={() => {}} />);
    await user.tab();

    show();

    const region = screen.getByRole('status');

    expect(region).toBeEmptyDOMElement();
    await waitFor(() => expect(region).toHaveTextContent('Your change was not saved'));
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Save' })).toHaveFocus();
  });

  it('reloads from the keyboard', async () => {
    const user = userEvent.setup();
    const onReload = vi.fn();
    renderThemed(<ConflictState onReload={onReload} />);

    await user.tab();
    expect(screen.getByRole('button', { name: 'Reload' })).toHaveFocus();
    await user.keyboard('{Enter}');

    expect(onReload).toHaveBeenCalledOnce();
  });

  it('passes the axe check', async () => {
    const { container } = renderThemed(<ConflictState onReload={() => {}} />);
    await screen.findByText(/was not saved/);

    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });
});

describe('StaleDataState', () => {
  it('fills its empty live region with the last-updated time without taking focus', async () => {
    const { user, show } = renderAfterAction(
      <StaleDataState lastUpdated="14:05 EST" onRefresh={() => {}} />,
    );
    await user.tab();

    show();
    const region = screen.getByRole('status');

    expect(region).toBeEmptyDOMElement();
    await waitFor(() => expect(region).toHaveTextContent('Last updated 14:05 EST.'));
    expect(screen.getByRole('button', { name: 'Save' })).toHaveFocus();
  });

  it('refreshes from the keyboard', async () => {
    const user = userEvent.setup();
    const onRefresh = vi.fn();
    renderThemed(<StaleDataState lastUpdated="14:05 EST" onRefresh={onRefresh} />);

    await user.tab();
    expect(screen.getByRole('button', { name: 'Refresh' })).toHaveFocus();
    await user.keyboard('{Enter}');

    expect(onRefresh).toHaveBeenCalledOnce();
  });

  it('passes the axe check', async () => {
    const { container } = renderThemed(
      <StaleDataState lastUpdated="14:05 EST" onRefresh={() => {}} />,
    );
    await screen.findByText(/Last updated/);

    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });
});

describe('UnknownOutcomeState', () => {
  it('fills its empty live region with the uncertainty without taking focus or retrying', async () => {
    const onRetry = vi.fn();
    const { user, show } = renderAfterAction(<UnknownOutcomeState onRetry={onRetry} />);
    await user.tab();

    show();

    const region = screen.getByRole('status');

    expect(region).toBeEmptyDOMElement();
    await waitFor(() => expect(region).toHaveTextContent('may or may not have happened'));
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Save' })).toHaveFocus();
    expect(onRetry).not.toHaveBeenCalled();
  });

  it('never retries by itself, however long it stays up', () => {
    vi.useFakeTimers();
    const onRetry = vi.fn();
    renderThemed(<UnknownOutcomeState onRetry={onRetry} />);

    vi.advanceTimersByTime(60 * 60 * 1000);
    vi.useRealTimers();

    expect(onRetry).not.toHaveBeenCalled();
  });

  it('retries only when the user asks', async () => {
    const user = userEvent.setup();
    const onRetry = vi.fn();
    renderThemed(<UnknownOutcomeState onRetry={onRetry} />);

    await user.click(screen.getByRole('button', { name: 'Retry' }));

    expect(onRetry).toHaveBeenCalledOnce();
  });

  it('offers no retry when not given one', () => {
    renderThemed(<UnknownOutcomeState />);

    expect(screen.queryByRole('button')).not.toBeInTheDocument();
  });

  it('passes the axe check', async () => {
    const { container } = renderThemed(<UnknownOutcomeState onRetry={() => {}} />);
    await screen.findByText(/may or may not/);

    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });
});
