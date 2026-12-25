import Button from '@mui/material/Button';
import Link from '@mui/material/Link';
import TextField from '@mui/material/TextField';
import Typography from '@mui/material/Typography';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';

import { AppTheme } from '../index';
import { findAxeViolations } from '../testing/axe';

function renderThemed() {
  return render(
    <AppTheme>
      <main>
        <h1>Theme</h1>
        <Button variant="contained">Save</Button>
        <Link href="/help">Help</Link>
        <Link component="button">Retry</Link>
        <TextField label="Tail number" />
      </main>
    </AppTheme>,
  );
}

const styleSheet = () =>
  Array.from(document.querySelectorAll('style'), (style) => style.textContent).join('');

describe('AppTheme', () => {
  it('paints the page in zinc with Geist text', () => {
    renderThemed();

    const body = getComputedStyle(document.body);
    expect(body.backgroundColor).toBe('rgb(9, 9, 11)');
    expect(body.color).toBe('rgb(250, 250, 250)');
    expect(body.fontFamily).toContain('Geist Variable');
  });

  it('draws pill buttons in the accent with monospace uppercase labels', () => {
    renderThemed();

    const button = getComputedStyle(screen.getByRole('button', { name: 'Save' }));
    expect(button.backgroundColor).toBe('rgb(255, 138, 92)');
    expect(button.borderRadius).toBe('999px');
    expect(button.textTransform).toBe('uppercase');
    expect(button.fontFamily).toContain('Geist Mono Variable');
  });

  it('greys secondary text', () => {
    render(
      <AppTheme>
        <Typography color="textSecondary">Parked overnight</Typography>
      </AppTheme>,
    );

    expect(getComputedStyle(screen.getByText('Parked overnight')).color).toBe('rgb(161, 161, 170)');
  });

  it('removes transitions when reduced motion is requested', () => {
    renderThemed();

    expect(styleSheet()).toMatch(/@media \(prefers-reduced-motion: reduce\)\{[^}]*transition:none/);
  });

  // jsdom does not evaluate media queries, so this checks where the animation rules sit.
  it('animates ripples only when reduced motion is not requested', async () => {
    const user = userEvent.setup();
    renderThemed();

    await user.tab(); // Keyboard focus starts a ripple, which adds the ripple styles.

    const animations = Array.from(document.styleSheets)
      .flatMap((sheet) => Array.from(sheet.cssRules, (rule) => rule.cssText))
      .filter((css) => /MuiTouchRipple[^{]*\{[^}]*animation-name/.test(css));
    expect(animations).not.toEqual([]);
    for (const css of animations) {
      expect(css).toMatch(/^@media \(prefers-reduced-motion: no-preference\)/);
    }
  });

  it('outlines keyboard-focused buttons and links in the accent', async () => {
    const user = userEvent.setup();
    renderThemed();

    // A link rendered as a button drops the browser outline, unlike an anchor.
    for (const name of ['Save', 'Help', 'Retry']) {
      await user.tab();
      const element = screen.getByText(name);
      expect(element).toHaveFocus();
      expect(getComputedStyle(element).outline, `${name} has a focus ring`).toBe(
        '2px solid rgb(255, 138, 92)',
      );
    }
  });

  it('has no accessibility violations', async () => {
    const { baseElement } = renderThemed();

    await expect(findAxeViolations(baseElement)).resolves.toEqual([]);
  });
});
