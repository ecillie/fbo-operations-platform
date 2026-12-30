import Box from '@mui/material/Box';
import Button from '@mui/material/Button';
import Typography from '@mui/material/Typography';
import type { ReactNode } from 'react';

// A natively disabled button drops the keyboard focus when it disables under the user, so this one
// only says that it is disabled and ignores the click.
function PageButton({
  disabled,
  onClick,
  children,
}: {
  disabled: boolean;
  onClick: () => void;
  children: ReactNode;
}) {
  return (
    <Button
      aria-disabled={disabled}
      disableRipple={disabled}
      onClick={disabled ? undefined : onClick}
      sx={{
        '&[aria-disabled="true"]': {
          color: 'action.disabled',
          backgroundColor: 'transparent',
          cursor: 'default',
        },
      }}
    >
      {children}
    </Button>
  );
}

export function TablePaging({
  label,
  page,
  size,
  total,
  loading = false,
  onPageChange,
}: {
  label: string;
  page: number;
  size: number;
  total: number;
  // True while the rows on screen are still those of the page before.
  loading?: boolean;
  onPageChange: (page: number) => void;
}) {
  // The page that uses this shows its own empty state.
  if (total === 0) {
    return null;
  }

  const lastPage = Math.ceil(total / size) - 1;
  // Rows can go away while a later page is open, which leaves no range to show.
  const range =
    page > lastPage
      ? `No rows on this page, ${total} in total`
      : `${page * size + 1} to ${Math.min((page + 1) * size, total)} of ${total}`;

  return (
    <Box
      component="nav"
      aria-label={`${label} pages`}
      sx={{
        display: 'flex',
        flexWrap: 'wrap',
        alignItems: 'center',
        justifyContent: 'flex-end',
        gap: 1,
      }}
    >
      <Typography role="status" variant="body2">
        {loading ? `Loading page ${page + 1}` : range}
      </Typography>
      <PageButton disabled={page === 0} onClick={() => onPageChange(Math.min(page - 1, lastPage))}>
        Previous
      </PageButton>
      <PageButton disabled={page >= lastPage} onClick={() => onPageChange(page + 1)}>
        Next
      </PageButton>
    </Box>
  );
}
