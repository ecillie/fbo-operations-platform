import Box from '@mui/material/Box';
import Button from '@mui/material/Button';
import Link from '@mui/material/Link';
import MenuItem from '@mui/material/MenuItem';
import Typography from '@mui/material/Typography';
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
  StaleDataState,
  StatusChip,
  TablePaging,
  UnavailableState,
} from '../../shared';
import { type VisitHistoryFilters, visitHistoryQuery } from './queries';
import { parseTailNumber } from './tailNumber';

type Visit = Schemas['AircraftVisit'];

export interface VisitHistoryPageProps {
  client: ApiClient;
  /** The airport's IANA zone. */
  timeZone: string;
}

const FIELDS = [
  'tailNumber',
  'status',
  'arrivalDateFrom',
  'arrivalDateTo',
  'departureDateFrom',
  'departureDateTo',
] as const;

type Fields = Record<(typeof FIELDS)[number], string>;

const RANGES = [
  { legend: 'Arrival dates', from: 'arrivalDateFrom', to: 'arrivalDateTo' },
  { legend: 'Departure dates', from: 'departureDateFrom', to: 'departureDateTo' },
] as const;

// The API refuses a page whose first row is past this.
const LAST_PAGE = Math.floor(2147483647 / 25);

const isStatus = (value: string): value is NonNullable<VisitHistoryFilters['status']> =>
  value === 'DEPARTED' || value === 'CANCELLED';

function isDate(value: string) {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value) || value.startsWith('0000')) {
    return false;
  }
  const date = new Date(`${value}T00:00:00Z`);
  // An impossible day such as February 30 rolls over to another date.
  return !Number.isNaN(date.getTime()) && date.toISOString().startsWith(value);
}

/** The page of the list an address names, or the first page when it names none. */
function pageNumber(value: string | null) {
  const page = /^\d+$/.test(value ?? '') ? Number(value) : 0;
  return page <= LAST_PAGE ? page : 0;
}

/** What the filter fields hold for an address. A status or date that is not one is left out. */
function readFields(params: URLSearchParams): Fields {
  const read = (name: keyof Fields, accepts: (value: string) => boolean) => {
    const value = params.get(name) ?? '';
    return accepts(value) ? value : '';
  };
  return {
    tailNumber: (params.get('tailNumber') ?? '').trim(),
    status: read('status', isStatus),
    arrivalDateFrom: read('arrivalDateFrom', isDate),
    arrivalDateTo: read('arrivalDateTo', isDate),
    departureDateFrom: read('departureDateFrom', isDate),
    departureDateTo: read('departureDateTo', isDate),
  };
}

/** The filters to send, or the message of each field that keeps them from being sent. */
function checkFields(fields: Fields) {
  const filters: VisitHistoryFilters = {};
  const errors: Partial<Fields> = {};

  if (fields.tailNumber) {
    const { value, valid } = parseTailNumber(fields.tailNumber);
    if (valid) {
      filters.tailNumber = value;
    } else {
      errors.tailNumber =
        'Enter the whole tail number: 2 to 12 letters, digits or hyphens, starting with a letter or digit.';
    }
  }
  if (isStatus(fields.status)) {
    filters.status = fields.status;
  }
  for (const { from, to } of RANGES) {
    if (fields[from]) {
      filters[from] = fields[from];
    }
    if (fields[to]) {
      filters[to] = fields[to];
    }
    if (fields[from] && fields[to] && fields[to] < fields[from]) {
      errors[to] = 'The end date must not be before the start date.';
    }
  }
  return { filters, errors };
}

function FilterForm({
  applied,
  errors,
  timeZone,
  onApply,
}: {
  applied: Fields;
  errors: Partial<Fields>;
  timeZone: string;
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
        sx={{ width: 220 }}
      >
        <MenuItem value="ALL">Departed and cancelled</MenuItem>
        <MenuItem value="DEPARTED">Departed</MenuItem>
        <MenuItem value="CANCELLED">Cancelled</MenuItem>
      </FormField>
      {RANGES.map(({ legend, from, to }) => (
        <Box key={legend} component="fieldset" sx={{ border: 0, m: 0, p: 0, minWidth: 0 }}>
          <Typography component="legend" variant="body2" color="textSecondary" sx={{ mb: 1 }}>
            {legend} ({timeZone})
          </Typography>
          <Box sx={{ display: 'flex', flexWrap: 'wrap', alignItems: 'flex-start', gap: 1 }}>
            <FormField {...field(from)} label="From" type="date" sx={{ width: 180 }} />
            <FormField {...field(to)} label="To" type="date" sx={{ width: 180 }} />
          </Box>
        </Box>
      ))}
      <Button type="submit" variant="contained">
        Apply filters
      </Button>
    </Box>
  );
}

function time(actual: string | null, estimated: string | null, timeZone: string) {
  if (actual !== null) {
    return formatDatedInstant(actual, timeZone);
  }
  return estimated === null
    ? 'Not recorded'
    : `${formatDatedInstant(estimated, timeZone)} (estimated)`;
}

/** The departed and cancelled visits, with the filters and the page kept in the address. */
export function VisitHistoryPage({ client, timeZone }: VisitHistoryPageProps) {
  const [params, setParams] = useSearchParams();
  const fields = readFields(params);
  const { filters, errors } = checkFields(fields);
  const page = pageNumber(params.get('page'));
  const valid = Object.keys(errors).length === 0;

  const { data, dataUpdatedAt, error, isPending, refetch } = useQuery({
    ...visitHistoryQuery(client, filters, page),
    enabled: valid,
    // The last page stays while the next one loads, so the page controls keep the focus. The visits
    // of other filters never stand in.
    placeholderData: (previous, previousQuery) =>
      JSON.stringify(previousQuery?.queryKey[3]) === JSON.stringify(filters) ? previous : undefined,
  });

  const applyFilters = (next: Fields) => {
    setParams((current) => {
      const search = new URLSearchParams(current);
      for (const name of FIELDS) {
        const value = next[name].trim();
        if (value === '' || (name === 'status' && !isStatus(value))) {
          search.delete(name);
        } else if (name === 'tailNumber') {
          const tail = parseTailNumber(value);
          search.set(name, tail.valid ? tail.value : value);
        } else {
          search.set(name, value);
        }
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
      render: ({ status }) =>
        status === 'CANCELLED' ? (
          <StatusChip label="Cancelled" tone="error" />
        ) : (
          <StatusChip label="Departed" tone="neutral" />
        ),
    },
    {
      id: 'arrival',
      header: 'Arrival',
      render: (visit) => time(visit.actualArrivalAt, visit.estimatedArrivalAt, timeZone),
    },
    {
      id: 'departure',
      header: 'Departure',
      render: (visit) => time(visit.actualDepartureAt, visit.estimatedDepartureAt, timeZone),
    },
  ];

  function results() {
    if (!valid) {
      return null;
    }
    if (!data) {
      if (isPending) {
        return <LoadingState message="Loading the visit history" />;
      }
      return (
        <UnavailableState
          message="The visit history could not be loaded."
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
                ? 'No departed or cancelled visit matches these filters.'
                : 'No visit has departed or been cancelled yet.'
            }
          />
        ) : (
          <DataTable
            caption="Departed and cancelled visits"
            columns={columns}
            rows={data.visits}
            rowKey={(visit) => visit.visitId}
          />
        )}
        <TablePaging
          label="Visit history"
          page={page}
          size={data.page.size}
          total={data.page.totalElements}
          onPageChange={changePage}
        />
      </Box>
    );
  }

  return (
    <PageLayout
      title="Visit history"
      actions={
        <Button variant="outlined" component={RouterLink} to="/visits">
          Active visits
        </Button>
      }
    >
      <FilterForm applied={fields} errors={errors} timeZone={timeZone} onApply={applyFilters} />
      {results()}
    </PageLayout>
  );
}
