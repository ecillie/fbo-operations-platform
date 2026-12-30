import type { ApiFailure, Schemas } from '../../api';
import { ParkingRecordForm } from './ParkingRecordForm';

type ParkingArea = Schemas['ParkingArea'];

export type AreaFormProps = {
  areas: ParkingArea[];
  saving: boolean;
  failure: ApiFailure | null;
  onUnsavedChange?: (unsaved: boolean) => void;
} & (
  | { record?: undefined; onSubmit: (values: Schemas['ParkingAreaCreateRequest']) => void }
  | { record: ParkingArea; onSubmit: (values: Schemas['ParkingAreaUpdateRequest']) => void }
);

export function AreaForm({ record, onSubmit, ...props }: AreaFormProps) {
  return (
    <ParkingRecordForm
      {...props}
      idPrefix="area"
      record={record && { ...record, area: record.parentAreaCode ?? '' }}
      areaSelect={{
        field: 'parentAreaCode',
        label: 'Parent area',
        none: 'No parent (top-level area)',
        omit: record?.code,
      }}
      onSubmit={({ code, area, name, notes }) => {
        const values = { parentAreaCode: area || null, name, notes };
        if (record) {
          onSubmit(values);
        } else {
          onSubmit({ code, ...values });
        }
      }}
    />
  );
}
