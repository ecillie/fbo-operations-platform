import Alert from '@mui/material/Alert';
import { useMutation, type UseMutationOptions } from '@tanstack/react-query';
import { useEffect, useRef, useState } from 'react';

import { ApiFailure } from '../../api';
import { type ChangedField, SavedState, UnavailableState, UnknownOutcomeState } from '../../shared';

/** A field of the form, compared between the record it opened with and the record as it is now. */
type ComparedField<Body> = {
  field: keyof Body;
  label: string;
  shown?: (value: string | null) => string;
};

/**
 * Saving a record from a form that reads it once. Save reads the record again first, and when a
 * field of the form changed since the form opened, nothing is sent until the person has chosen. A
 * change that the person's own save made, although its answer was lost, is not asked about.
 */
export function useCheckedSave<
  Body extends { [Field in keyof Body]: string | null },
  Item extends Body,
  Answer extends Item,
  Variables,
>({
  record,
  read,
  mutation,
  variables,
  compared,
}: {
  // The record to open the form with, once there is one.
  record: Item | undefined;
  // Reads the record past the cache.
  read: () => Promise<Item>;
  mutation: UseMutationOptions<Answer, Error, Variables>;
  variables: (body: Body) => Variables;
  compared: ComparedField<Body>[];
}) {
  const save = useMutation(mutation);
  // The record the form opened with. A new version mounts the form again.
  const [opened, setOpened] = useState<{ record: Item; version: number }>();
  const [unsaved, setUnsaved] = useState(false);
  const [checking, setChecking] = useState(false);
  const [readFailure, setReadFailure] = useState<ApiFailure>();
  const [conflict, setConflict] = useState<{ current: Item; body: Body }>();
  // What the last save sent, when its answer was lost and it may have taken effect.
  const [unanswered, setUnanswered] = useState<Body>();

  if (!opened && record) {
    setOpened({ record, version: 0 });
  }

  // A read still under way when the person leaves must not be followed by a save.
  const mounted = useRef(true);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);

  function open(next: Item) {
    setOpened((now) => ({ record: next, version: now!.version + 1 }));
    // The new form starts clean and does not say so.
    setUnsaved(false);
  }

  function send(body: Body) {
    setConflict(undefined);
    setUnanswered(undefined);
    save.mutate(variables(body), {
      onSuccess: open,
      onError: (error) => {
        if (error instanceof ApiFailure && error.kind === 'unknown-outcome') {
          setUnanswered(body);
        }
      },
    });
  }

  async function submit(body: Body) {
    save.reset();
    setConflict(undefined);
    setReadFailure(undefined);
    setChecking(true);
    let current: Item;
    try {
      current = await read();
    } catch (error) {
      setReadFailure(error as ApiFailure);
      return;
    } finally {
      setChecking(false);
    }
    if (!mounted.current) {
      return;
    }
    const holds = (values: Body) => compared.every(({ field }) => values[field] === current[field]);
    if (holds(opened!.record)) {
      send(body);
    } else if (unanswered && holds(unanswered)) {
      // The save whose answer was lost took effect, so this change is the person's own.
      setOpened((now) => ({ record: current, version: now!.version }));
      send(body);
    } else {
      setConflict({ current, body });
    }
  }

  const changes: ChangedField[] = conflict
    ? compared
        .filter(({ field }) => opened!.record[field] !== conflict.current[field])
        .map(({ field, label, shown = (value) => value ?? '' }) => ({
          label,
          opened: shown(opened!.record[field]),
          current: shown(conflict.current[field]),
          typed: shown(conflict.body[field]),
        }))
    : [];

  return {
    opened,
    unsaved,
    setUnsaved,
    saving: checking || save.isPending,
    saved: save.isSuccess,
    failure: save.error instanceof ApiFailure ? save.error : null,
    readFailure,
    conflict: conflict && {
      changes,
      saveAnyway: () => {
        // The person has seen this version, so only a further change is asked about.
        setOpened((now) => ({ record: conflict.current, version: now!.version }));
        send(conflict.body);
      },
      takeNew: () => {
        setConflict(undefined);
        // From here on, a change back to what the lost save sent is someone else's.
        setUnanswered(undefined);
        open(conflict.current);
      },
    },
    submit: (body: Body) => void submit(body),
  };
}

/** What became of a save, for the outcomes the form does not show. */
export function saveOutcome({
  saved,
  failure,
  readFailure,
}: {
  saved: boolean;
  failure: ApiFailure | null;
  readFailure: ApiFailure | undefined;
}) {
  if (saved) {
    return <SavedState />;
  }
  if (readFailure) {
    return (
      <UnavailableState
        message="Nothing was saved, because the current record could not be read. You can send the form again."
        requestId={readFailure.requestId}
      />
    );
  }
  if (failure?.kind === 'unknown-outcome') {
    return <UnknownOutcomeState />;
  }
  if (
    failure?.kind === 'network' ||
    failure?.kind === 'timeout' ||
    failure?.code === 'CONCURRENT_MODIFICATION'
  ) {
    return <Alert severity="warning">Nothing was saved. You can send the form again.</Alert>;
  }
  return null;
}
