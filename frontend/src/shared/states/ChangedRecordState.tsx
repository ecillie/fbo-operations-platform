import Stack from '@mui/material/Stack';

import { DataTable, type DataTableColumn } from '../tables/DataTable';
import { FocusableButton } from './FocusableButton';
import { OutcomeAlert } from './OutcomeStates';

export type ChangedField = {
  label: string;
  opened: string;
  current: string;
  typed: string;
};

const shown = (value: string) => (value.trim() ? value : 'Empty');

const columns: DataTableColumn<ChangedField>[] = [
  { id: 'field', header: 'Field', render: (change) => change.label },
  { id: 'opened', header: 'When you opened the form', render: (change) => shown(change.opened) },
  { id: 'current', header: 'Now', render: (change) => shown(change.current) },
  { id: 'typed', header: 'You typed', render: (change) => shown(change.typed) },
];

export function ChangedRecordState({
  changes,
  onSaveAnyway,
  onTakeNew,
  saving,
}: {
  changes: ChangedField[];
  onSaveAnyway: () => void;
  onTakeNew: () => void;
  saving: boolean;
}) {
  return (
    <Stack spacing={2}>
      <OutcomeAlert
        severity="warning"
        action={
          <>
            <FocusableButton color="inherit" disabled={saving} onClick={onSaveAnyway}>
              Save anyway
            </FocusableButton>
            <FocusableButton color="inherit" disabled={saving} onClick={onTakeNew}>
              Take the new version
            </FocusableButton>
          </>
        }
      >
        Someone else changed this record. Nothing has been saved yet.
      </OutcomeAlert>
      <DataTable
        caption="Changed fields"
        columns={columns}
        // Two fields can have the same label, so a row is known by its place.
        rows={changes.map((change, place) => ({ ...change, place }))}
        rowKey={({ place }) => String(place)}
      />
    </Stack>
  );
}
