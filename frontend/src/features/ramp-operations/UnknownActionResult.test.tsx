import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { ComponentProps } from 'react';
import { describe, expect, it, vi } from 'vitest';

import { ApiFailure } from '../../api';
import { AppTheme } from '../../shared';
import { UnknownActionResult } from './UnknownActionResult';

type State = ComponentProps<typeof UnknownActionResult>['action']['state'];

function renderResult(state: State) {
  const action = { state, retry: vi.fn(), discard: vi.fn() };
  const user = userEvent.setup();
  const view = render(
    <AppTheme>
      <UnknownActionResult action={action} />
    </AppTheme>,
  );
  return { ...view, action, user };
}

const button = (name: string) => screen.queryByRole('button', { name });

describe('UnknownActionResult', () => {
  it('shows nothing while the result is not unknown', () => {
    const { container } = renderResult({ status: 'idle' });

    expect(container).toBeEmptyDOMElement();
  });

  it('offers Retry and Discard', async () => {
    const { action, user } = renderResult({ status: 'unknown', retrying: false });

    await user.click(button('Retry')!);
    await user.click(button('Discard')!);

    expect(action.retry).toHaveBeenCalledTimes(1);
    expect(action.discard).toHaveBeenCalledTimes(1);
  });

  it('leaves Retry out until the wait is over, and says why the last retry failed', () => {
    renderResult({
      status: 'unknown',
      retrying: false,
      retryAt: Date.now() + 30_000,
      failure: new ApiFailure({ kind: 'rate-limited', message: 'Too many requests.' }),
    });

    expect(screen.getByText('Retry will be offered after a short wait.')).toBeInTheDocument();
    expect(screen.getByText(/did not get through: Too many requests\./)).toBeInTheDocument();
    expect(button('Retry')).not.toBeInTheDocument();
    expect(button('Discard')).toBeEnabled();
  });

  it('makes both unavailable while a retry is running', async () => {
    const { action, user } = renderResult({ status: 'unknown', retrying: true });

    expect(await screen.findByText(/The request is being sent again\./)).toBeInTheDocument();
    expect(button('Retry')).toHaveAttribute('aria-disabled', 'true');
    expect(button('Discard')).toHaveAttribute('aria-disabled', 'true');

    await user.click(button('Retry')!);
    await user.click(button('Discard')!);

    expect(action.retry).not.toHaveBeenCalled();
    expect(action.discard).not.toHaveBeenCalled();
  });
});
