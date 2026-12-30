import Alert from '@mui/material/Alert';
import Box from '@mui/material/Box';
import Button from '@mui/material/Button';
import MenuItem from '@mui/material/MenuItem';
import Typography from '@mui/material/Typography';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { type FormEvent, useId, useRef, useState } from 'react';

import { type ApiClient, ApiFailure, type Schemas } from '../../api';
import {
  DataTable,
  EmptyState,
  FormField,
  LoadingState,
  SavedState,
  UnavailableState,
  UnknownOutcomeState,
} from '../../shared';
import {
  removeParkingAreaPreferenceMutation,
  removeParkingSpotPreferenceMutation,
  saveParkingAreaPreferenceMutation,
  saveParkingSpotPreferenceMutation,
} from './mutations';
import {
  aircraftCategoriesQuery,
  parkingAreaPreferencesQuery,
  parkingKeys,
  parkingSpotPreferencesQuery,
} from './queries';

type Target = { kind: 'area' | 'spot'; code: string };

const MAX_RANK = 32767;
const RANK_ERROR = `Enter a whole number from 1 to ${MAX_RANK}.`;

function parseRank(text: string) {
  const trimmed = text.trim();
  const rank = Number(trimmed);
  return /^\d+$/.test(trimmed) && rank >= 1 && rank <= MAX_RANK ? rank : undefined;
}

/** How the editor as a whole tells the outcome of the changes its forms send. */
type Report = { start: () => void; done: () => void; lost: () => void };

/** The changes of one form. A refusal stays with the form; other outcomes go to the editor. */
function usePreferenceWrites(client: ApiClient, { kind, code }: Target, report: Report) {
  const queryClient = useQueryClient();
  const saveArea = useMutation(saveParkingAreaPreferenceMutation(client, queryClient));
  const saveSpot = useMutation(saveParkingSpotPreferenceMutation(client, queryClient));
  const removeArea = useMutation(removeParkingAreaPreferenceMutation(client, queryClient));
  const removeSpot = useMutation(removeParkingSpotPreferenceMutation(client, queryClient));
  const [refusal, setRefusal] = useState<string>();

  async function send(write: () => Promise<unknown>) {
    setRefusal(undefined);
    report.start();
    try {
      await write();
    } catch (error) {
      const failure = error as ApiFailure;
      if (failure.kind === 'unknown-outcome') {
        report.lost();
        return 'lost';
      }
      setRefusal(failure.message);
      return 'refused';
    }
    report.done();
    return 'done';
  }

  async function removeRank(categoryCode: string) {
    try {
      await (kind === 'area'
        ? removeArea.mutateAsync({ areaCode: code, categoryCode })
        : removeSpot.mutateAsync({ spotCode: code, categoryCode }));
    } catch (error) {
      // Someone else removed it first, which is what was asked for.
      if ((error as ApiFailure).code !== 'PARKING_PREFERENCE_NOT_FOUND') {
        throw error;
      }
      const preferences =
        kind === 'area' ? parkingKeys.areaPreferences(code) : parkingKeys.spotPreferences(code);
      void queryClient.invalidateQueries({ queryKey: preferences });
      void queryClient.invalidateQueries({ queryKey: parkingKeys.spots() });
    }
  }

  const saving = saveArea.isPending || saveSpot.isPending;
  const removing = removeArea.isPending || removeSpot.isPending;

  return {
    refusal,
    saving,
    removing,
    save: (categoryCode: string, rank: number) =>
      send(() => {
        const variables = { categoryCode, body: { rank } };
        return kind === 'area'
          ? saveArea.mutateAsync({ areaCode: code, ...variables })
          : saveSpot.mutateAsync({ spotCode: code, ...variables });
      }),
    remove: (categoryCode: string) => send(() => removeRank(categoryCode)),
  };
}

type FormProps = { client: ApiClient; target: Target; report: Report };

function RankForm({
  client,
  target,
  report,
  categoryCode,
  name,
  rank,
}: FormProps & { categoryCode: string; name: string; rank: number }) {
  const id = useId();
  const input = useRef<HTMLInputElement>(null);
  // Null shows the rank of the list, so that a later read is not hidden.
  const [draft, setDraft] = useState<string | null>(null);
  const [invalid, setInvalid] = useState(false);
  const { refusal, saving, removing, save, remove } = usePreferenceWrites(client, target, report);
  const busy = saving || removing;

  async function submit(event: FormEvent) {
    event.preventDefault();
    if (busy) {
      return;
    }
    const parsed = parseRank(draft ?? String(rank));
    setInvalid(parsed === undefined);
    if (parsed === undefined) {
      input.current?.focus();
    } else if ((await save(categoryCode, parsed)) !== 'refused') {
      setDraft(null);
    }
  }

  return (
    <Box component="form" noValidate onSubmit={(event) => void submit(event)}>
      <Box sx={{ display: 'flex', flexWrap: 'wrap', alignItems: 'flex-start', gap: 1 }}>
        <FormField
          id={id}
          label={`Rank for ${name}`}
          value={draft ?? String(rank)}
          onChange={(event) => setDraft(event.target.value)}
          error={invalid ? RANK_ERROR : undefined}
          inputRef={input}
          size="small"
          slotProps={{ htmlInput: { inputMode: 'numeric' } }}
        />
        <Button type="submit" aria-label={`Save rank for ${name}`} loading={saving}>
          Save
        </Button>
        <Button
          aria-label={`Remove ${name}`}
          loading={removing}
          disabled={saving}
          onClick={() => void remove(categoryCode)}
        >
          Remove
        </Button>
      </Box>
      {refusal && <Alert severity="error">{refusal}</Alert>}
    </Box>
  );
}

function AddForm({
  client,
  target,
  report,
  categories,
}: FormProps & { categories: Schemas['AircraftCategory'][] }) {
  const id = useId();
  const categoryId = `${id}-category`;
  const rankId = `${id}-rank`;
  const [category, setCategory] = useState('');
  const [rank, setRank] = useState('');
  const [errors, setErrors] = useState<{ category?: string; rank?: string }>({});
  const { refusal, saving, save } = usePreferenceWrites(client, target, report);
  // A category can get a rank from elsewhere while it is chosen here.
  const chosen = categories.some(({ code }) => code === category) ? category : '';

  async function submit(event: FormEvent) {
    event.preventDefault();
    if (saving) {
      return;
    }
    const parsed = parseRank(rank);
    const found = {
      category: chosen ? undefined : 'Choose a category.',
      rank: parsed === undefined ? RANK_ERROR : undefined,
    };
    setErrors(found);
    if (!chosen || parsed === undefined) {
      document.getElementById(chosen ? rankId : categoryId)?.focus();
      // After a lost answer the entry stays, so that it can be sent again.
    } else if ((await save(chosen, parsed)) === 'done') {
      setCategory('');
      setRank('');
    }
  }

  return (
    <Box
      component="form"
      noValidate
      onSubmit={(event) => void submit(event)}
      sx={{ display: 'flex', flexDirection: 'column', gap: 2, maxWidth: 480 }}
    >
      <FormField
        id={categoryId}
        label="New category"
        select
        value={chosen}
        onChange={(event) => setCategory(event.target.value)}
        error={errors.category}
        // A list portalled to the body would be outside every landmark.
        slotProps={{ select: { MenuProps: { disablePortal: true } } }}
      >
        {categories.map(({ code, name }) => (
          <MenuItem key={code} value={code}>
            {name}
          </MenuItem>
        ))}
      </FormField>
      <FormField
        id={rankId}
        label="Rank of the new category"
        value={rank}
        onChange={(event) => setRank(event.target.value)}
        error={errors.rank}
        slotProps={{ htmlInput: { inputMode: 'numeric' } }}
      />
      {refusal && <Alert severity="error">{refusal}</Alert>}
      <Box>
        <Button type="submit" variant="contained" loading={saving}>
          Add
        </Button>
      </Box>
    </Box>
  );
}

function Editor({
  client,
  target,
  canEdit,
}: {
  client: ApiClient;
  target: Target;
  canEdit: boolean;
}) {
  const areaPreferences = useQuery({
    ...parkingAreaPreferencesQuery(client, target.code),
    enabled: target.kind === 'area',
  });
  const spotPreferences = useQuery({
    ...parkingSpotPreferencesQuery(client, target.code),
    enabled: target.kind === 'spot',
  });
  const preferences = target.kind === 'area' ? areaPreferences : spotPreferences;
  const categories = useQuery(aircraftCategoriesQuery(client));
  const [outcome, setOutcome] = useState({ saved: false, lost: false });
  const report: Report = {
    start: () => setOutcome({ saved: false, lost: false }),
    done: () => setOutcome((now) => ({ ...now, saved: true })),
    lost: () => setOutcome((now) => ({ ...now, lost: true })),
  };

  const failed = [preferences, categories].find((query) => query.isError);
  const failure = failed?.error;
  const unavailable = failure && (
    <UnavailableState
      message={failure.message}
      requestId={failure instanceof ApiFailure ? failure.requestId : undefined}
      onRetry={() => {
        void preferences.refetch();
        void categories.refetch();
      }}
    />
  );
  if (!preferences.data || !categories.data) {
    return unavailable || <LoadingState message="Loading category preferences" />;
  }

  const names = new Map(categories.data.map(({ code, name }) => [code, name]));
  const nameOf = (code: string) => names.get(code) ?? code;
  const rows = [...preferences.data].sort((a, b) =>
    nameOf(a.categoryCode).localeCompare(nameOf(b.categoryCode)),
  );
  const unranked = categories.data.filter(
    ({ code }) => !rows.some(({ categoryCode }) => categoryCode === code),
  );

  return (
    <Box sx={{ display: 'flex', flexDirection: 'column', gap: 2 }}>
      <Typography>
        A lower rank number is stronger.
        {target.kind === 'spot' &&
          ' A rank set on this spot replaces the rank of its area for the same category.'}
      </Typography>
      {unavailable}
      {outcome.lost && <UnknownOutcomeState />}
      {outcome.saved && <SavedState />}
      {rows.length ? (
        <DataTable
          caption={`Aircraft categories that prefer this ${target.kind}`}
          rows={rows}
          rowKey={({ categoryCode }) => categoryCode}
          columns={[
            {
              id: 'category',
              header: 'Category',
              render: ({ categoryCode }) => nameOf(categoryCode),
            },
            {
              id: 'rank',
              header: 'Rank',
              render: ({ categoryCode, rank }) =>
                canEdit ? (
                  <RankForm
                    client={client}
                    target={target}
                    report={report}
                    categoryCode={categoryCode}
                    name={nameOf(categoryCode)}
                    rank={rank}
                  />
                ) : (
                  rank
                ),
            },
          ]}
        />
      ) : (
        <EmptyState message={`No aircraft category prefers this ${target.kind}.`} />
      )}
      {canEdit &&
        (unranked.length ? (
          <AddForm client={client} target={target} report={report} categories={unranked} />
        ) : (
          <EmptyState message="There is no other aircraft category to add." />
        ))}
    </Box>
  );
}

/** The aircraft categories that prefer an area or a spot. Each row is saved by itself. */
export function PreferenceEditor(props: { client: ApiClient; target: Target; canEdit: boolean }) {
  // What was typed for one area or spot must not carry over to another.
  return <Editor key={`${props.target.kind}:${props.target.code}`} {...props} />;
}
