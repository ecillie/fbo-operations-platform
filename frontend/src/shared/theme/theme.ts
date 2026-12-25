import { createTheme } from '@mui/material/styles';

const zinc = {
  50: '#fafafa',
  400: '#a1a1aa',
  500: '#71717a',
  800: '#27272a',
  900: '#18181b',
  950: '#09090b',
};
const accent = '#ff8a5c';
const sans = "'Geist Variable', system-ui, sans-serif";
const mono = "'Geist Mono Variable', ui-monospace, monospace";
const pill = 999;
const corner = 12;

const label = {
  fontFamily: mono,
  letterSpacing: '0.08em',
  textTransform: 'uppercase',
} as const;

const focusRing = { outline: `2px solid ${accent}`, outlineOffset: 2 };

export const theme = createTheme({
  palette: {
    mode: 'dark',
    primary: { main: accent, contrastText: zinc[950] },
    background: { default: zinc[950], paper: zinc[900] },
    text: { primary: zinc[50], secondary: zinc[400] },
    divider: zinc[800],
  },
  typography: {
    fontFamily: sans,
    button: { ...label, fontWeight: 500 },
    overline: label,
  },
  shape: { borderRadius: corner },
  // MUI then drops its transitions and ripple animations for people who ask for reduced motion.
  motion: { reducedMotion: 'system' },
  components: {
    MuiCssBaseline: { styleOverrides: { ':focus-visible': focusRing } },
    // ButtonBase and Link remove or replace the browser outline, so they need their own ring.
    MuiButtonBase: { styleOverrides: { root: { '&.Mui-focusVisible': focusRing } } },
    MuiLink: { styleOverrides: { root: { '&.Mui-focusVisible': focusRing } } },
    MuiPaper: {
      defaultProps: { variant: 'outlined' },
      styleOverrides: { root: { backgroundImage: 'none' } },
    },
    MuiAppBar: { styleOverrides: { root: { borderWidth: '0 0 1px' } } },
    MuiDrawer: { styleOverrides: { paper: { borderWidth: '0 1px 0 0' } } },
    MuiButton: { styleOverrides: { root: { borderRadius: pill } } },
    MuiToggleButton: { styleOverrides: { root: { borderRadius: pill } } },
    MuiToggleButtonGroup: { styleOverrides: { root: { borderRadius: pill } } },
    MuiChip: { styleOverrides: { root: { ...label, borderRadius: pill } } },
    MuiOutlinedInput: {
      styleOverrides: {
        // The extra inset keeps text and the floating label clear of the rounded ends.
        root: {
          borderRadius: pill,
          '&.MuiInputBase-multiline': { borderRadius: corner, paddingLeft: 26 },
          '&:not(.MuiInputBase-adornedStart) > :is(input, .MuiSelect-select)': { paddingLeft: 26 },
        },
        // The notch is sized by a hidden copy of the label, so it has to be set in the same type.
        // The default border is under the 3:1 that a control's boundary needs.
        notchedOutline: { borderColor: zinc[500], paddingInline: 20, '& legend': label },
      },
    },
    // Typography takes `textSecondary` only, and would silently drop the dotted form.
    MuiTypography: {
      variants: [{ props: { color: 'text.secondary' }, style: { color: zinc[400] } }],
    },
    MuiFormLabel: { styleOverrides: { root: label } },
    MuiInputLabel: { styleOverrides: { outlined: { left: 12 } } },
    MuiTableCell: { styleOverrides: { head: label } },
  },
});
