import Button from '@mui/material/Button';
import { render } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { ReactNode } from 'react';

import { AppTheme } from '../index';

export function renderThemed(content: ReactNode) {
  return render(
    <AppTheme>
      <main>{content}</main>
    </AppTheme>,
  );
}

// Renders the content only after `show`, as when a request starts or settles. The button stands
// for the control the user last pressed, so a test can check that focus stays on it.
export function renderAfterAction(content: ReactNode, actionLabel: string) {
  const user = userEvent.setup();
  const view = (shown: boolean) => (
    <AppTheme>
      <main>
        <Button>{actionLabel}</Button>
        {shown && content}
      </main>
    </AppTheme>
  );
  const { rerender } = render(view(false));
  return { user, show: () => rerender(view(true)) };
}
