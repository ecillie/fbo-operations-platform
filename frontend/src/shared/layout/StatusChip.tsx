import Chip from '@mui/material/Chip';

export type StatusTone = 'neutral' | 'info' | 'success' | 'warning' | 'error';

// The label carries the meaning; the tone only reinforces it.
export function StatusChip({ label, tone }: { label: string; tone: StatusTone }) {
  return (
    <Chip
      label={label}
      color={tone === 'neutral' ? 'default' : tone}
      variant="outlined"
      size="small"
    />
  );
}
