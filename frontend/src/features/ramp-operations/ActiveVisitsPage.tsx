import Box from '@mui/material/Box';
import Button from '@mui/material/Button';
import Link from '@mui/material/Link';
import MenuItem from '@mui/material/MenuItem';
import { useQuery } from '@tanstack/react-query';
import { type SubmitEvent, useId, useState } from 'react';
import { Link as RouterLink, useSearchParams } from 'react-router';

import { type ApiClient, ApiFailure, type Schemas } from '../../api';
import {
  DataTable,
  type DataTableColumn,
  EmptyState,
  formatDatedInstant,
  formatIdentifier,
  formatInstant,
  FormField,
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
import { STATUSES, TAIL_NUMBER_ERROR } from './visitList';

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
  const filters: ActiveVisitFilters = {};
  const errors: Partial<Fields> = {};

  if (fields.tailNumber) {
    const { value, valid } = parseTailNumber(fields.tailNumber);
    if (valid) {
      filters.tailNumber = value;
    } else {
      errors.tailNumber = TAIL_NUMBER_ERROR;
    }
  }
  if (isStatus(fields.status)) {
    filters.status = fields.status;
  }
  return { filters, errors };
}

function FilterForm({
  applied,
  errors,
  onApply,
}: {
  applied: Fields;
  errors: Partial<Fields>;
  onApply: (fields: Fields) => void;
}) {
  const id = useId();
  const source = JSON.stringify(applied);
  const [draft, setDraft] = useState({ source, fields: applied });
  // The address changed under the form, as on going back. Remounting instead would drop the focus.
  if (draft.source !== source) {
    setDraft({ source, fields: applied });
  }

  const field = (name: keyof Fields) => ({
    id: `${id}-${name}`,
    value: draft.fields[name],
    error: errors[name],
    onChange: ({ target }: { target: { value: string } }) =>
      setDraft((current) => ({
        ...current,
        fields: { ...current.fields, [name]: target.value },
      })),
  });

  const submit = (event: SubmitEvent) => {
    event.preventDefault();
    onApply(draft.fields);
  };

  return (
    <Box
      component="form"
      noValidate
      aria-label="Filters"
      onSubmit={submit}
      sx={{ display: 'flex', flexWrap: 'wrap', alignItems: 'flex-start', gap: 2, mb: 3 }}
    >
      <FormField
        {...field('tailNumber')}
        label="Tail number"
        helperText="The whole tail number, such as N172SP."
        sx={{ width: 280 }}
      />
      <FormField
        {...field('status')}
        label="Status"
        select
        value={draft.fields.status || 'ALL'}
        // A list portalled to the body would be outside every landmark.
        slotProps={{ select: { MenuProps: { disablePortal: true } } }}
        sx={{ width: 260 }}
      >
        <MenuItem value="ALL">Expected, inbound and on ramp</MenuItem>
        <MenuItem value="EXPECTED">{STATUSES.EXPECTED.label}</MenuItem>
        <MenuItem value="INBOUND">{STATUSES.INBOUND.label}</MenuItem>
        <MenuItem value="ON_RAMP">{STATUSES.ON_RAMP.label}</MenuItem>
      </FormField>
      <Button type="submit" variant="contained">
        Apply filters
      </Button>
    </Box>
  );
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
      <FilterForm applied={fields} errors={errors} onApply={applyFilters} />
      {results()}
    </PageLayout>
  );
}
