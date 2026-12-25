import { EmptyState, PageHeading } from '../shared';

export { PageHeading };

export function PlaceholderPage({ title }: { title: string }) {
  return (
    <>
      <PageHeading title={title} />
      <EmptyState message="There is nothing here yet." />
    </>
  );
}
