import { EmptyState, PageHeading } from '../shared';

export function PlaceholderPage({ title }: { title: string }) {
  return (
    <>
      <PageHeading title={title} />
      <EmptyState message="There is nothing here yet." />
    </>
  );
}
