import Typography from '@mui/material/Typography';

import { PageHeading } from '../shared';

export { PageHeading };

export function PlaceholderPage({ title }: { title: string }) {
  return (
    <>
      <PageHeading title={title} />
      <Typography color="text.secondary">There is nothing here yet.</Typography>
    </>
  );
}
