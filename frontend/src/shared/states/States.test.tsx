import { screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';

import { EmptyState, LoadingState, UnavailableState } from '../index';
import { findAxeViolations } from '../testing/axe';
import { renderAfterAction, renderThemed } from '../testing/render';

describe('LoadingState', () => {
  it('fills its empty live region with the message without taking focus', async () => {
    const { user, show } = renderAfterAction(
      <LoadingState message="Loading aircraft" />,
      'Refresh',
    );
    await user.tab();

    show();
    const region = screen.getByRole('status');

    expect(region).toHaveTextContent(/^$/);
    await waitFor(() => expect(region).toHaveTextContent('Loading aircraft'));
    expect(screen.getByRole('button', { name: 'Refresh' })).toHaveFocus();
  });

  it('passes the axe check', async () => {
    const { container } = renderThemed(<LoadingState message="Loading aircraft" />);
    await screen.findByText('Loading aircraft');

    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });
});

describe('EmptyState', () => {
  it('shows its message and passes the axe check', async () => {
    const { container } = renderThemed(<EmptyState message="No aircraft on the ramp." />);

    expect(screen.getByText('No aircraft on the ramp.')).toBeInTheDocument();
    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });
});

describe('UnavailableState', () => {
  it('announces its message without taking focus', async () => {
    const { user, show } = renderAfterAction(
      <UnavailableState message="Aircraft are unavailable." onRetry={() => {}} />,
      'Refresh',
    );
    await user.tab();

    show();

    expect(screen.getByRole('alert')).toHaveTextContent('Aircraft are unavailable.');
    expect(screen.getByRole('button', { name: 'Refresh' })).toHaveFocus();
  });

  it('retries from the keyboard', async () => {
    const user = userEvent.setup();
    const onRetry = vi.fn();
    renderThemed(<UnavailableState message="Aircraft are unavailable." onRetry={onRetry} />);

    await user.tab();
    expect(screen.getByRole('button', { name: 'Retry' })).toHaveFocus();
    await user.keyboard('{Enter}');
    await user.keyboard(' ');

    expect(onRetry).toHaveBeenCalledTimes(2);
  });

  it('shows the request ID and passes the axe check', async () => {
    const { container } = renderThemed(
      <UnavailableState
        message="Aircraft are unavailable."
        requestId="req-7f3a"
        onRetry={() => {}}
      />,
    );

    expect(screen.getByRole('alert')).toHaveTextContent('Request ID: req-7f3a');
    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });

  it('leaves out the request ID and retry when not given them', () => {
    renderThemed(<UnavailableState message="Aircraft are unavailable." />);

    expect(screen.getByRole('alert')).not.toHaveTextContent('Request ID');
    expect(screen.queryByRole('button')).not.toBeInTheDocument();
  });
});
