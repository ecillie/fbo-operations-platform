import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { useState } from 'react';
import { describe, expect, it, vi } from 'vitest';

import { AppTheme, TablePaging } from '../index';
import { findAxeViolations } from '../testing/axe';

function view(
  page: number,
  total: number,
  onPageChange: (page: number) => void = () => {},
  loading?: boolean,
) {
  return (
    <AppTheme>
      <main>
        <TablePaging
          label="Active visits"
          page={page}
          size={25}
          total={total}
          loading={loading}
          onPageChange={onPageChange}
        />
      </main>
    </AppTheme>
  );
}

function Paged({ total }: { total: number }) {
  const [page, setPage] = useState(0);
  return view(page, total, setPage);
}

const previous = () => screen.getByRole('button', { name: 'Previous' });
const next = () => screen.getByRole('button', { name: 'Next' });

describe('TablePaging', () => {
  it.each([
    { page: 0, total: 130, range: '1 to 25 of 130' },
    { page: 1, total: 130, range: '26 to 50 of 130' },
    { page: 5, total: 130, range: '126 to 130 of 130' },
  ])('shows $range', ({ page, total, range }) => {
    render(view(page, total));

    expect(screen.getByRole('status')).toHaveTextContent(range);
  });

  it.each([
    { page: 0, total: 130, previousDisabled: 'true', nextDisabled: 'false' },
    { page: 1, total: 130, previousDisabled: 'false', nextDisabled: 'false' },
    { page: 5, total: 130, previousDisabled: 'false', nextDisabled: 'true' },
    { page: 1, total: 50, previousDisabled: 'false', nextDisabled: 'true' },
    { page: 0, total: 3, previousDisabled: 'true', nextDisabled: 'true' },
  ])(
    'disables the buttons that lead nowhere on page $page of $total rows',
    ({ page, total, previousDisabled, nextDisabled }) => {
      render(view(page, total));

      expect(previous()).toHaveAttribute('aria-disabled', previousDisabled);
      expect(next()).toHaveAttribute('aria-disabled', nextDisabled);
    },
  );

  it('asks for the neighbouring page', async () => {
    const user = userEvent.setup();
    const onPageChange = vi.fn();
    render(view(2, 130, onPageChange));

    await user.click(previous());
    await user.click(next());

    expect(onPageChange.mock.calls).toEqual([[1], [3]]);
  });

  it('ignores a disabled button', async () => {
    const user = userEvent.setup();
    const onPageChange = vi.fn();
    render(view(0, 3, onPageChange));

    await user.click(previous());
    await user.click(next());
    await user.keyboard('{Enter} ');

    expect(onPageChange).not.toHaveBeenCalled();
  });

  it('keeps the focus on a button that becomes disabled', async () => {
    const user = userEvent.setup();
    render(<Paged total={50} />);

    await user.tab();
    await user.tab();
    expect(next()).toHaveFocus();
    await user.keyboard('{Enter}');

    expect(screen.getByRole('status')).toHaveTextContent('26 to 50 of 50');
    expect(next()).toHaveAttribute('aria-disabled', 'true');
    expect(next()).toHaveFocus();
  });

  it('changes the announced text only when the range or the total changes', () => {
    const { rerender } = render(view(0, 130));
    const status = screen.getByRole('status');
    const observer = new MutationObserver(() => {});
    observer.observe(status, { subtree: true, childList: true, characterData: true });

    rerender(view(0, 130));
    expect(observer.takeRecords()).toEqual([]);

    rerender(view(0, 131));
    expect(observer.takeRecords()).not.toEqual([]);

    rerender(view(1, 131));
    expect(observer.takeRecords()).not.toEqual([]);
    expect(screen.getByRole('status')).toBe(status);
    expect(status).toHaveTextContent('26 to 50 of 131');
    observer.disconnect();
  });

  it('names the page that is loading in place of the range, with the buttons still usable', async () => {
    const user = userEvent.setup();
    const onPageChange = vi.fn();
    const { rerender } = render(view(1, 130, onPageChange, true));
    const status = screen.getByRole('status');

    expect(status).toHaveTextContent(/^Loading page 2$/);
    await user.click(previous());
    await user.click(next());
    expect(onPageChange.mock.calls).toEqual([[0], [2]]);

    rerender(view(1, 130, onPageChange, false));
    expect(screen.getByRole('status')).toBe(status);
    expect(status).toHaveTextContent(/^26 to 50 of 130$/);
    expect(next()).toHaveFocus();
  });

  it('leads from a page past the end to the last page that exists', async () => {
    const user = userEvent.setup();
    const onPageChange = vi.fn();
    render(view(5, 30, onPageChange));

    expect(screen.getByRole('status')).toHaveTextContent('No rows on this page, 30 in total');
    expect(next()).toHaveAttribute('aria-disabled', 'true');
    await user.click(previous());

    expect(onPageChange.mock.calls).toEqual([[1]]);
  });

  it('shows nothing when there are no rows', () => {
    render(view(0, 0));

    expect(screen.queryByRole('navigation')).not.toBeInTheDocument();
    expect(screen.queryByRole('status')).not.toBeInTheDocument();
    expect(screen.queryByRole('button')).not.toBeInTheDocument();
  });

  it('names the list and passes the axe check', async () => {
    const { container } = render(view(0, 130));

    expect(screen.getByRole('navigation', { name: 'Active visits pages' })).toBeInTheDocument();
    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });
});
