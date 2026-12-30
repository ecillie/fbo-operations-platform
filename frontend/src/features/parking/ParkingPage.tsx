import Box from '@mui/material/Box';
import Button from '@mui/material/Button';
import Link from '@mui/material/Link';
import { useQuery } from '@tanstack/react-query';
import { Link as RouterLink, useSearchParams } from 'react-router';

import { ApiFailure, type Schemas } from '../../api';
import {
  EmptyState,
  formatInstant,
  LoadingState,
  PageLayout,
  StaleDataState,
  UnavailableState,
} from '../../shared';
import { AreaTree } from './AreaTree';
import { parkingAreaTreeQuery } from './queries';
import { SpotList, type SpotListProps } from './SpotList';

type ParkingArea = Schemas['ParkingArea'];

type ParkingPageProps = Pick<SpotListProps, 'client' | 'timeZone' | 'renderOccupant'> & {
  canEdit: boolean;
};

const AREA_LIST_WIDTH = 280;

function findArea(areas: ParkingArea[], code: string): ParkingArea | undefined {
  for (const area of areas) {
    const found = area.code === code ? area : findArea(area.children, code);
    if (found) {
      return found;
    }
  }
  return undefined;
}

/** The page of the list an address names, or the first page when it names none. */
function pageNumber(value: string | null) {
  const page = /^\d+$/.test(value ?? '') ? Number(value) : 0;
  return Number.isSafeInteger(page) ? page : 0;
}

export function ParkingPage({ client, canEdit, timeZone, renderOccupant }: ParkingPageProps) {
  const {
    data: areas,
    dataUpdatedAt,
    error,
    isPending,
    refetch,
  } = useQuery(parkingAreaTreeQuery(client));
  const [params, setParams] = useSearchParams();
  const areaCode = params.get('area');
  const page = pageNumber(params.get('page'));

  const selectArea = (code: string | null) => {
    setParams((current) => {
      const next = new URLSearchParams(current);
      if (code === null) {
        next.delete('area');
      } else {
        next.set('area', code);
      }
      next.delete('page');
      return next;
    });
  };

  const changePage = (to: number) => {
    setParams((current) => {
      const next = new URLSearchParams(current);
      next.set('page', String(to));
      return next;
    });
  };

  function spots(tree: ParkingArea[]) {
    const area = areaCode === null ? undefined : findArea(tree, areaCode);
    if (areaCode !== null && !area) {
      return <EmptyState message="This parking area is not known." />;
    }
    return (
      <>
        {area && (
          <Link
            component={RouterLink}
            to={`/parking/areas/${encodeURIComponent(area.code)}`}
            sx={{ display: 'inline-block', mb: 2 }}
          >
            View area {area.name}
          </Link>
        )}
        <SpotList
          client={client}
          areaCode={area?.code}
          page={page}
          onPageChange={changePage}
          renderOccupant={renderOccupant}
          timeZone={timeZone}
        />
      </>
    );
  }

  function content() {
    if (!areas) {
      if (isPending) {
        return <LoadingState message="Loading the parking areas" />;
      }
      return (
        <UnavailableState
          message="The parking areas could not be loaded."
          requestId={error instanceof ApiFailure ? error.requestId : undefined}
          onRetry={() => void refetch()}
        />
      );
    }
    return (
      <>
        {error && (
          <Box sx={{ mb: 2 }}>
            <StaleDataState
              lastUpdated={formatInstant(new Date(dataUpdatedAt).toISOString(), timeZone)}
              onRefresh={() => void refetch()}
            />
          </Box>
        )}
        {areas.length === 0 ? (
          <EmptyState message="There are no parking areas yet." />
        ) : (
          // AppShell calls lg and up a desktop.
          <Box sx={{ display: 'flex', flexDirection: { xs: 'column', lg: 'row' }, gap: 3 }}>
            <Box sx={{ width: { lg: AREA_LIST_WIDTH }, flexShrink: 0 }}>
              <AreaTree areas={areas} selected={areaCode} onSelect={selectArea} />
            </Box>
            <Box sx={{ flexGrow: 1, minWidth: 0 }}>{spots(areas)}</Box>
          </Box>
        )}
      </>
    );
  }

  return (
    <PageLayout
      title="Parking"
      actions={
        canEdit && (
          <>
            <Button variant="contained" component={RouterLink} to="/parking/new-area">
              New area
            </Button>
            {areas && areas.length > 0 && (
              <Button variant="outlined" component={RouterLink} to="/parking/new-spot">
                New spot
              </Button>
            )}
          </>
        )
      }
    >
      {content()}
    </PageLayout>
  );
}
