import Button, { type ButtonProps } from '@mui/material/Button';
import type { ReactNode } from 'react';

// The `disabled` attribute drops the keyboard focus when a button becomes unavailable under the
// user, so this one only says that it is disabled and ignores the press.
export function FocusableButton({
  color,
  disabled,
  onClick,
  children,
}: {
  color?: ButtonProps['color'];
  disabled: boolean;
  onClick: () => void;
  children: ReactNode;
}) {
  return (
    <Button
      color={color}
      aria-disabled={disabled}
      disableRipple={disabled}
      onClick={disabled ? undefined : onClick}
      sx={{
        '&[aria-disabled="true"]': {
          color: 'action.disabled',
          backgroundColor: 'transparent',
          cursor: 'default',
        },
      }}
    >
      {children}
    </Button>
  );
}
