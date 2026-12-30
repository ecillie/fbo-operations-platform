import Box from '@mui/material/Box';
import Button from '@mui/material/Button';
import Link from '@mui/material/Link';
import { useQuery } from '@tanstack/react-query';
import { Link as RouterLink, useSearchParams } from 'react-router';

import { type ApiClient, ApiFailure, type Schemas } from '../../api';
import {
  DataTable,
  type DataTableColumn,
  EmptyState,
  formatDatedInstant,
  formatIdentifier,
  formatInstant,
  LoadingState,
  PageLayout,
  pageNumber,
  StaleDataState,
  StatusChip,
  TablePaging,
  UnavailableState,
} from '../../shared';
import { type ActiveVisitFilters, activeVisitsQuery } from './queries';
import { parseTailNumber } from './tailNumber';
import { checkTailNumber, VisitFilterForm } from './VisitFilterForm';
import { STATUSES } from './visitList';

type Visit = Schemas['AircraftVisit'];

export interface ActiveVisitsPageProps {
  client: ApiClient;
  canEdit: boolean;
  /** The airport's IANA zone. */
  timeZone: string;
}

interface Fields {
  tailNumber: string;
  status: string;
}

const isStatus = (value: string): value is NonNullable<ActiveVisitFilters['status']> =>
  value === 'EXPECTED' || value === 'INBOUND' || value === 'ON_RAMP';

/** What the filter fields hold for an address. A status that is not one is left out. */
function readFields(params: URLSearchParams): Fields {
  const status = params.get('status') ?? '';
  return {
    tailNumber: (params.get('tailNumber') ?? '').trim(),
    status: isStatus(status) ? status : '',
  };
}

/** The filters to send, or the message of each field that keeps them from being sent. */
function checkFields(fields: Fields) {
  const tail = checkTailNumber(fields.tailNumber);
  const filters: ActiveVisitFilters = tail.filters;
  if (isStatus(fields.status)) {
    filters.status = fields.status;
  }
  return { filters, errors: tail.errors };
}

/** The expected, inbound and on-ramp visits, with the filters and the page kept in the address. */
export function ActiveVisitsPage({ client, canEdit, timeZone }: ActiveVisitsPageProps) {
  const [params, setParams] = useSearchParams();
  const fields = readFields(params);
  const { filters, errors } = checkFields(fields);
  const page = pageNumber(params.get('page'));
  const valid = Object.keys(errors).length === 0;

  const { data, dataUpdatedAt, error, isPending, isPlaceholderData, refetch } = useQuery({
    ...activeVisitsQuery(client, filters, page),
    enabled: valid,
    // The last page stays while the next one loads, so the page controls keep the focus. The visits
    // of other filters never stand in.
    placeholderData: (previous, previousQuery) =>
      JSON.stringify(previousQuery?.queryKey[3]) === JSON.stringify(filters) ? previous : undefined,
  });

  const applyFilters = (next: Fields) => {
    setParams((current) => {
      const search = new URLSearchParams(current);
      const tailNumber = next.tailNumber.trim();
      if (tailNumber === '') {
        search.delete('tailNumber');
      } else {
        const tail = parseTailNumber(tailNumber);
        search.set('tailNumber', tail.valid ? tail.value : tailNumber);
      }
      if (isStatus(next.status)) {
        search.set('status', next.status);
      } else {
        search.delete('status');
      }
      search.delete('page');
      return search;
    });
  };

  const changePage = (to: number) => {
    setParams((current) => {
      const search = new URLSearchParams(current);
      search.set('page', String(to));
      return search;
    });
  };

  const time = (utc: string | null) =>
    utc === null ? 'Not known' : formatDatedInstant(utc, timeZone);

  const columns: DataTableColumn<Visit>[] = [
    {
      id: 'tailNumber',
      header: 'Tail number',
      render: ({ visitId, tailNumber }) => (
        <Link component={RouterLink} to={`/visits/${encodeURIComponent(visitId)}`}>
          {formatIdentifier(tailNumber)}
        </Link>
      ),
    },
    {
      id: 'status',
      header: 'Status',
      render: ({ status }) => <StatusChip {...STATUSES[status]} />,
    },
    {
      id: 'spot',
      header: 'Spot',
      render: ({ parkingSpotCode }) =>
        parkingSpotCode === null ? 'No spot' : formatIdentifier(parkingSpotCode),
    },
    {
      id: 'estimatedArrival',
      header: 'Estimated arrival',
      render: (visit) => time(visit.estimatedArrivalAt),
    },
    {
      id: 'estimatedDeparture',
      header: 'Estimated departure',
      render: (visit) => time(visit.estimatedDepartureAt),
    },
  ];

  function results() {
    if (!valid) {
      return null;
    }
    if (!data) {
      if (isPending) {
        return <LoadingState message="Loading the active visits" />;
      }
      return (
        <UnavailableState
          message="The active visits could not be loaded."
          requestId={error instanceof ApiFailure ? error.requestId : undefined}
          onRetry={() => void refetch()}
        />
      );
    }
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
            message={
              Object.keys(filters).length > 0
                ? 'No expected, inbound or on-ramp visit matches these filters.'
                : 'No visit is expected, inbound or on the ramp.'
            }
          />
        ) : (
          <DataTable
            caption="Expected, inbound and on-ramp visits"
            columns={columns}
            rows={data.visits}
            rowKey={(visit) => visit.visitId}
          />
        )}
        <TablePaging
          label="Active visit"
          page={page}
          size={data.page.size}
          total={data.page.totalElements}
          loading={isPlaceholderData}
          onPageChange={changePage}
        />
      </Box>
    );
  }

  return (
    <PageLayout
      title="Active visits"
      actions={
        <>
          {canEdit && (
            <Button variant="contained" component={RouterLink} to="/visits/new">
              New visit
            </Button>
          )}
          <Button variant="outlined" component={RouterLink} to="/visits/history">
            Visit history
          </Button>
        </>
      }
    >
      <VisitFilterForm
        applied={fields}
        errors={errors}
        statuses={['EXPECTED', 'INBOUND', 'ON_RAMP']}
        allStatusesLabel="Expected, inbound and on ramp"
        statusWidth={260}
        onApply={applyFilters}
      />
      {results()}
    </PageLayout>
  );
}
