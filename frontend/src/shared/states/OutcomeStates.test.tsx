import { screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';

import { ConflictState, SavedState, StaleDataState, UnknownOutcomeState } from '../index';
import { findAxeViolations } from '../testing/axe';
import { renderAfterAction, renderThemed } from '../testing/render';

describe('ConflictState', () => {
  it('fills its empty live region with the unsaved change without taking focus', async () => {
    const { user, show } = renderAfterAction(<ConflictState onReload={() => {}} />, 'Save');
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

describe('SavedState', () => {
  it('fills its empty live region with Saved without taking focus', async () => {
    const { user, show } = renderAfterAction(<SavedState />, 'Save');
    await user.tab();

    show();
    const region = screen.getByRole('status');

    expect(region).toBeEmptyDOMElement();
    await waitFor(() => expect(region).toHaveTextContent('Saved'));
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Save' })).toHaveFocus();
  });

  it('passes the axe check', async () => {
    const { container } = renderThemed(<SavedState />);
    await screen.findByText('Saved');

    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });
});

describe('StaleDataState', () => {
  it('fills its empty live region with the last-updated time without taking focus', async () => {
    const { user, show } = renderAfterAction(
      <StaleDataState lastUpdated="14:05 EST" onRefresh={() => {}} />,
      'Save',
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
    const { user, show } = renderAfterAction(<UnknownOutcomeState onRetry={onRetry} />, 'Save');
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

  it('offers retry and discard and warns that a discarded request can still take effect', async () => {
    const user = userEvent.setup();
    const onRetry = vi.fn();
    const onDiscard = vi.fn();
    renderThemed(<UnknownOutcomeState onRetry={onRetry} onDiscard={onDiscard} />);

    await user.click(screen.getByRole('button', { name: 'Discard' }));

    expect(onDiscard).toHaveBeenCalledOnce();
    expect(onRetry).not.toHaveBeenCalled();
    expect(screen.getByRole('button', { name: 'Retry' })).toBeEnabled();
    await waitFor(() =>
      expect(screen.getByRole('status')).toHaveTextContent(
        'the first request can still take effect',
      ),
    );
  });

  it('disables both buttons and says the request is being sent again while retrying', async () => {
    renderThemed(<UnknownOutcomeState onRetry={() => {}} onDiscard={() => {}} retrying />);

    expect(screen.getByRole('button', { name: 'Retry' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Discard' })).toBeDisabled();
    await waitFor(() =>
      expect(screen.getByRole('status')).toHaveTextContent('The request is being sent again.'),
    );
  });

  it('passes the axe check', async () => {
    const { container } = renderThemed(
      <UnknownOutcomeState onRetry={() => {}} onDiscard={() => {}} />,
    );
    await screen.findByText(/may or may not/);

    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });
});
