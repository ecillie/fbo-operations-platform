import Box from '@mui/material/Box';
import Link from '@mui/material/Link';
import { useQuery } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import { Link as RouterLink } from 'react-router';

import { type ApiClient, ApiFailure, type Schemas } from '../../api';
import {
  DataTable,
  type DataTableColumn,
  EmptyState,
  formatInstant,
  LoadingState,
  StaleDataState,
  TablePaging,
  UnavailableState,
} from '../../shared';
import { parkingSpotPageQuery } from './queries';

type ParkingSpot = Schemas['ParkingSpot'];

export type SpotListProps = {
  client: ApiClient;
  // Undefined for the spots of all areas.
  areaCode: string | undefined;
  page: number;
  onPageChange: (page: number) => void;
  // What to show for the aircraft on an occupied spot, or null when it is not known.
  renderOccupant?: (spot: ParkingSpot) => ReactNode;
  // The airport's IANA zone.
  timeZone: string;
};

const SERVICE_STATUS: Record<ParkingSpot['operationalStatus'], string> = {
  AVAILABLE: 'In service',
  OUT_OF_SERVICE: 'Out of service',
};

export function SpotList({
  client,
  areaCode,
  page,
  onPageChange,
  renderOccupant,
  timeZone,
}: SpotListProps) {
  const { data, dataUpdatedAt, error, isPending, isPlaceholderData, refetch } = useQuery({
    ...parkingSpotPageQuery(client, areaCode, page),
    // The last page stays while the next one loads, so the page controls keep the focus. Another
    // area's spots never stand in.
    placeholderData: (previous, previousQuery) =>
      previousQuery?.queryKey[3].areaCode === areaCode ? previous : undefined,
  });

  if (!data) {
    if (isPending) {
      return <LoadingState message="Loading the parking spots" />;
    }
    return (
      <UnavailableState
        message="The parking spots could not be loaded."
        requestId={error instanceof ApiFailure ? error.requestId : undefined}
        onRetry={() => void refetch()}
      />
    );
  }

  const columns: DataTableColumn<ParkingSpot>[] = [
    {
      id: 'spot',
      header: 'Spot',
      render: ({ code }) => (
        <Link component={RouterLink} to={`/parking/spots/${encodeURIComponent(code)}`}>
          {code}
        </Link>
      ),
    },
    { id: 'name', header: 'Name', render: (spot) => spot.name },
    {
      id: 'service',
      header: 'Service status',
      render: (spot) => SERVICE_STATUS[spot.operationalStatus],
    },
    {
      id: 'occupancy',
      header: 'Occupancy',
      render: (spot) => (spot.occupied ? 'Occupied' : 'Not occupied'),
    },
    {
      id: 'aircraft',
      header: 'Aircraft',
      render: (spot) => (spot.occupied ? (renderOccupant?.(spot) ?? 'Aircraft not known') : 'None'),
    },
  ];

  return (
    <Box sx={{ display: 'flex', flexDirection: 'column', gap: 2 }}>
      {error && (
        <StaleDataState
          lastUpdated={formatInstant(new Date(dataUpdatedAt).toISOString(), timeZone)}
          onRefresh={() => void refetch()}
        />
      )}
      {data.page.totalElements === 0 ? (
        <EmptyState
          message={areaCode ? 'This area has no parking spots.' : 'There are no parking spots.'}
        />
      ) : (
        <DataTable
          caption="Parking spots"
          columns={columns}
          rows={data.items}
          rowKey={(spot) => spot.code}
        />
      )}
      <TablePaging
        label="Parking spot"
        page={page}
        size={data.page.size}
        total={data.page.totalElements}
        loading={isPlaceholderData}
        onPageChange={onPageChange}
      />
    </Box>
  );
}
