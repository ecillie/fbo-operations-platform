import Box from '@mui/material/Box';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useEffect, useRef, useState } from 'react';

import { type ApiClient, ApiFailure, type Schemas } from '../../api';
import { ConflictState, UnknownOutcomeState } from '../../shared';
import { AirportSettingsForm } from './AirportSettingsForm';
import { updateAirportSettingsMutation } from './mutations';

// Owns the save, so closing the editor detaches one still in flight from the page.
export function AirportSettingsEditor({
  client,
  settings,
  onSaved,
  onReload,
  onCancel,
}: {
  client: ApiClient;
  // Left out on first setup.
  settings?: Schemas['AirportSettings'];
  onSaved: () => void;
  onReload: () => void;
  onCancel: () => void;
}) {
  const save = useMutation(updateAirportSettingsMutation(client, useQueryClient()));
  // Tells the form that a new answer arrived, so it moves focus to its error summary.
  const [failedSaves, setFailedSaves] = useState(0);

  const outcome = useRef<HTMLDivElement>(null);

  // Save is disabled while pending, which drops focus. A field refusal moves it to the form's error
  // summary; a conflict or unknown outcome has none, so the message takes it.
  useEffect(() => {
    outcome.current?.focus();
  }, [failedSaves]);

  const failure = save.error instanceof ApiFailure ? save.error : undefined;
  const conflict = failure?.kind === 'conflict';
  const unknown = failure?.kind === 'unknown-outcome';

  function submit(body: Schemas['AirportSettingsRequest']) {
    save.mutate(body, {
      onSuccess: () => onSaved(),
      onError: () => setFailedSaves((previous) => previous + 1),
    });
  }

  return (
    <>
      {(conflict || unknown) && (
        <Box ref={outcome} tabIndex={-1} sx={{ mb: 2 }}>
          {conflict ? <ConflictState onReload={onReload} /> : <UnknownOutcomeState />}
        </Box>
      )}
      <AirportSettingsForm
        settings={settings}
        onSubmit={submit}
        onCancel={onCancel}
        pending={save.isPending}
        serverErrors={failure && !conflict && !unknown ? refusalErrors(failure) : undefined}
        attempt={failedSaves}
      />
    </>
  );
}

// A 400 lists its fields, a broken rule names one in details, and other refusals name none.
function refusalErrors({ fieldErrors, details, message }: ApiFailure) {
  return fieldErrors.length ? [...fieldErrors] : [{ field: details?.field, message }];
}
