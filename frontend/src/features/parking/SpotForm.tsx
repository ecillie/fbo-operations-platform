import type { ApiFailure, Schemas } from '../../api';
import { ParkingRecordForm } from './ParkingRecordForm';

export type SpotFormProps = {
  areas: Schemas['ParkingArea'][];
  saving: boolean;
  failure: ApiFailure | null;
  onUnsavedChange?: (unsaved: boolean) => void;
} & (
  | { record?: undefined; onSubmit: (values: Schemas['ParkingSpotCreateRequest']) => void }
  | {
      record: Schemas['ParkingSpot'];
      onSubmit: (values: Schemas['ParkingSpotUpdateRequest']) => void;
    }
);

export function SpotForm({ record, onSubmit, ...props }: SpotFormProps) {
  return (
    <ParkingRecordForm
      {...props}
      idPrefix="spot"
      record={record && { ...record, area: record.areaCode }}
      areaSelect={{ field: 'areaCode', label: 'Area' }}
      onSubmit={({ code, area, name, notes }) => {
        const values = { areaCode: area, name, notes };
        if (record) {
          onSubmit(values);
        } else {
          onSubmit({ code, ...values });
        }
      }}
    />
  );
}
