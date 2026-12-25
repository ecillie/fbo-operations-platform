import Box from '@mui/material/Box';
import Typography from '@mui/material/Typography';
import { type ReactNode, useEffect } from 'react';

// The shell moves focus to this heading after navigating, which needs the tabIndex.
export function PageHeading({ title }: { title: string }) {
  // index.html already has a <title>, so a rendered <title> element would not take effect.
  useEffect(() => {
    document.title = `${title} - FBO Manager`;
  }, [title]);

  return (
    <Typography component="h1" variant="h4" tabIndex={-1} gutterBottom>
      {title}
    </Typography>
  );
}

export function PageLayout({
  title,
  description,
  actions,
  children,
}: {
  title: string;
  description?: string;
  actions?: ReactNode;
  children: ReactNode;
}) {
  return (
    <>
      {/* The actions drop below the title when the two no longer fit on one line. */}
      <Box
        sx={{
          display: 'flex',
          flexWrap: 'wrap',
          justifyContent: 'space-between',
          alignItems: 'flex-start',
          gap: 2,
          mb: 3,
        }}
      >
        <Box sx={{ minWidth: 0 }}>
          <PageHeading title={title} />
          {description && <Typography color="text.secondary">{description}</Typography>}
        </Box>
        {actions && <Box sx={{ display: 'flex', flexWrap: 'wrap', gap: 1 }}>{actions}</Box>}
      </Box>
      {children}
    </>
  );
}
