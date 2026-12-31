import Box from '@mui/material/Box';
import MenuItem from '@mui/material/MenuItem';
import Typography from '@mui/material/Typography';
import { useQuery } from '@tanstack/react-query';
import { useEffect, useRef, useState } from 'react';

import { type ApiClient, ApiFailure } from '../../api';
import { FormField, LoadingState, UnavailableState } from '../../shared';
import { allParkingSpotsQuery, rankedParkingSpotsQuery } from './queries';
import { type SpotBlock, type SpotChoice, spotChoices } from './spotChoices';

export type SpotPickerChoice = { spotCode: string | null; passesOver: string | null };

export type SpotPickerProps = {
  client: ApiClient;
  id: string;
  categoryCode: string;
  // The spot the aircraft stands on.
  currentSpotCode: string | null;
  value: string | null;
  onChange: (choice: SpotPickerChoice) => void;
  error?: string;
  disabled?: boolean;
};

const BLOCKS: Record<SpotBlock, { mark: string; cleared: string }> = {
  'out-of-service': { mark: 'Out of service', cleared: 'it went out of service' },
  'area-closed': { mark: 'Area closed', cleared: 'its area closed' },
  occupied: { mark: 'Occupied', cleared: 'another aircraft took it' },
};

function optionText({ spot, rank, blocked }: SpotChoice, present: boolean) {
  return [
    `${spot.code}, ${spot.name}`,
    present && 'Present spot',
    rank !== null && 'Preferred',
    blocked && BLOCKS[blocked].mark,
  ]
    .filter(Boolean)
    .join(' · ');
}

/** Why the chosen spot can no longer be held, or null while it can. */
function lossOf(code: string, chosen: SpotChoice | undefined, currentSpotCode: string | null) {
  if (code === currentSpotCode) {
    return 'the aircraft already stands there';
  }
  if (!chosen) {
    return 'it is no longer listed';
  }
  return chosen.blocked && BLOCKS[chosen.blocked].cleared;
}

export function SpotPicker({
  client,
  id,
  categoryCode,
  currentSpotCode,
  value,
  onChange,
  error,
  disabled,
}: SpotPickerProps) {
  const spots = useQuery(allParkingSpotsQuery(client));
  const ranked = useQuery(rankedParkingSpotsQuery(client, categoryCode));

  const choices =
    spots.data &&
    ranked.data &&
    spotChoices({ spots: spots.data, ranked: ranked.data, currentSpotCode });
  const chosen = choices?.find(({ spot }) => spot.code === value);
  const loss = choices && value !== null ? lossOf(value, chosen, currentSpotCode) : null;
  const passesOver = loss === null ? (chosen?.passesOver ?? null) : null;

  // Set while rendering, and kept until another spot is chosen.
  const [cleared, setCleared] = useState<string | null>(null);
  const clearedNow = loss && `The choice of spot ${value} was cleared: ${loss}.`;
  if (clearedNow && cleared !== clearedNow) {
    setCleared(clearedNow);
  } else if (!clearedNow && cleared && value !== null) {
    setCleared(null);
  }

  // What the form was last told, so that a refresh reports only what it changed.
  const reported = useRef<SpotPickerChoice>(null);
  const loaded = choices !== undefined;
  useEffect(() => {
    if (!loaded || value === null) {
      return;
    }
    const next = loss ? { spotCode: null, passesOver: null } : { spotCode: value, passesOver };
    if (
      reported.current?.spotCode !== next.spotCode ||
      reported.current.passesOver !== next.passesOver
    ) {
      reported.current = next;
      onChange(next);
    }
  }, [loaded, value, loss, passesOver, onChange]);

  if (!choices) {
    const failed = [spots, ranked].find((read) => read.isError && !read.data);
    if (!failed) {
      return <LoadingState message="Loading the spots" />;
    }
    return (
      <UnavailableState
        message="The spots could not be loaded."
        requestId={failed.error instanceof ApiFailure ? failed.error.requestId : undefined}
        onRetry={() => {
          void spots.refetch();
          void ranked.refetch();
        }}
      />
    );
  }

  function choose(spotCode: string) {
    const next = {
      spotCode,
      passesOver: choices?.find(({ spot }) => spot.code === spotCode)?.passesOver ?? null,
    };
    reported.current = next;
    onChange(next);
  }

  return (
    <Box>
      <FormField
        id={id}
        label="Parking spot"
        select
        fullWidth
        value={loss ? '' : (value ?? '')}
        onChange={(event) => choose(event.target.value)}
        error={error}
        disabled={disabled}
        // A list portalled to the body would be outside every landmark.
        slotProps={{ select: { MenuProps: { disablePortal: true } } }}
      >
        {choices.map((choice) => {
          const present = choice.spot.code === currentSpotCode;
          return (
            <MenuItem
              key={choice.spot.code}
              value={choice.spot.code}
              disabled={present || choice.blocked !== null}
              sx={{ whiteSpace: 'normal' }}
            >
              {optionText(choice, present)}
            </MenuItem>
          );
        })}
      </FormField>
      <Box role="status">
        {cleared && <Typography variant="body2">{cleared}</Typography>}
        {passesOver && (
          <Typography variant="body2">
            This choice passes over preferred spot {passesOver}.
          </Typography>
        )}
      </Box>
    </Box>
  );
}
