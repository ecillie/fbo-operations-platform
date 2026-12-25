import Typography from '@mui/material/Typography';
import { useEffect } from 'react';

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

export function PlaceholderPage({ title }: { title: string }) {
  return (
    <>
      <PageHeading title={title} />
      <Typography color="text.secondary">There is nothing here yet.</Typography>
    </>
  );
}
