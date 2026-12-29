import { AxeBuilder } from '@axe-core/playwright';
import { expect, type Locator, type Page, test } from '@playwright/test';

import { expireSessions, resetDatabase, seedWorker } from './support/db';
import { administrator, nonAdministrator, signIn, type TestUser } from './support/users';

const airportSettings = '/administration/airport-settings';

test.beforeEach(() => {
  resetDatabase();
});

const heading = (page: Page, name: string) => page.getByRole('heading', { name, level: 1 });
const button = (page: Page, name: string) => page.getByRole('button', { name, exact: true });
const link = (page: Page, name: string) => page.getByRole('link', { name, exact: true });
const field = (page: Page, name: string) => page.getByRole('textbox', { name, exact: true });
const timezone = (page: Page) => page.getByRole('combobox', { name: 'Timezone' });
const skipLink = (page: Page) => link(page, 'Skip to main content');
const saved = (page: Page) => page.getByRole('status').filter({ hasText: 'Saved' });

/** Scans the whole page, colour contrast included. Soft, so every screen of a test is scanned. */
async function expectNoViolations(page: Page, screen: string) {
  // A colour read halfway through a fade is not the screen's colour. A string, because the specs
  // are typed without the DOM.
  await page.evaluate(`Promise.allSettled(
    document.getAnimations()
      .filter((animation) => animation.effect.getComputedTiming().iterations !== Infinity)
      .map((animation) => animation.finished),
  )`);
  const { violations, passes } = await new AxeBuilder({ page }).analyze();
  const found = violations.map(({ id, nodes }) => ({
    rule: id,
    elements: nodes.map(({ target }) => target.join(' ')),
  }));
  expect.soft(found, `${screen}: violations`).toEqual([]);
  expect
    .soft(
      passes.map(({ id }) => id),
      `${screen}: contrast was judged`,
    )
    .toContain('color-contrast');
}

/** Focus is on a button, link, heading or region, on screen and ringed. */
async function expectFocusRing(target: Locator) {
  await expect(target).toBeFocused();
  await expect(target).toBeInViewport();
  await expect(target).toHaveCSS('outline-style', 'solid');
  await expect(target).toHaveCSS('outline-width', '2px');
}

/** Focus is in a form field, on screen, with its border thickened. */
async function expectFocusedField(page: Page, input: Locator) {
  await expect(input).toBeFocused();
  await expect(input).toBeInViewport();
  const outline = page.locator('.MuiInputBase-root', { has: input }).locator('fieldset');
  await expect(outline).toHaveCSS('border-top-width', '2px');
}

/** Presses Tab until focus reaches the control, as a keyboard user would. */
async function tabTo(page: Page, target: Locator) {
  await expect(target).toBeVisible();
  for (let presses = 0; presses < 20; presses += 1) {
    await page.keyboard.press('Tab');
    if (await target.and(page.locator(':focus')).count()) {
      break;
    }
  }
  await expectFocusRing(target);
}

/** From the signed-out screen, through the provider, to the app. No pointer is used. */
async function signInByKeyboard(page: Page, user: TestUser) {
  await tabTo(page, link(page, 'Sign in'));
  await page.keyboard.press('Enter');

  const username = page.getByRole('textbox', { name: 'Username or email' });
  await expect(username).toBeFocused();
  await page.keyboard.type(user.username);
  const password = page.getByRole('textbox', { name: 'Password' });
  for (let presses = 0; presses < 5; presses += 1) {
    await page.keyboard.press('Tab');
    if (await password.and(page.locator(':focus')).count()) {
      break;
    }
  }
  await expect(password).toBeFocused();
  await page.keyboard.type(user.password);
  await page.keyboard.press('Enter');
  await expect(button(page, 'Sign out')).toBeVisible();
}

test('the sign-in, operations and signed-out screens pass the scan', async ({ page }) => {
  await page.goto('/');
  await expect(heading(page, 'Sign-in required')).toBeVisible();
  await expectNoViolations(page, 'sign-in required');

  await signIn(page, administrator);
  await expect(heading(page, 'Operations')).toBeVisible();
  await expectNoViolations(page, 'operations');

  await button(page, 'Sign out').click();
  await expect(heading(page, 'Signed out')).toBeVisible();
  await expectNoViolations(page, 'signed out');
});

test('the session-ended screen passes the scan', async ({ page }) => {
  await page.goto('/');
  await signIn(page, administrator);

  expireSessions(administrator);
  await link(page, 'Administration').click();

  await expect(page.getByText('Your session ended. Sign in again to continue.')).toBeVisible();
  await expectNoViolations(page, 'session ended');
});

test('the screens of a worker without administration access pass the scan', async ({ page }) => {
  seedWorker(nonAdministrator, 'OPERATOR');
  await page.goto('/');
  await signIn(page, nonAdministrator);
  await expect(heading(page, 'Operations')).toBeVisible();
  await expect(link(page, 'Administration')).toBeHidden();
  await expectNoViolations(page, 'operations, without administration access');

  await page.goto(airportSettings);

  await expect(heading(page, 'Access denied')).toBeVisible();
  await expectNoViolations(page, 'access denied');
});

test('every airport settings view passes the scan', async ({ page }) => {
  await page.goto('/');
  await signIn(page, administrator);
  await link(page, 'Administration').click();
  await expect(page.getByText('No airport is set up yet.')).toBeVisible();
  await expectNoViolations(page, 'airport settings, empty');

  await button(page, 'Set up airport').click();
  await expect(field(page, 'ICAO code')).toBeVisible();
  await expectNoViolations(page, 'airport form, new');

  await button(page, 'Save').click();
  await expect(page.getByRole('alert', { name: 'There is a problem' })).toBeVisible();
  await expectNoViolations(page, 'airport form, validation errors');

  await timezone(page).fill('America/Ch');
  const chicago = page.getByRole('option', { name: 'America/Chicago' });
  // The whole option, so a list clipped by a container around it would fail.
  await expect(chicago).toBeInViewport({ ratio: 1 });
  await expectNoViolations(page, 'airport form, timezone list');
  await chicago.click();
  await expect(timezone(page)).toHaveValue('America/Chicago');

  await field(page, 'ICAO code').fill('KTST');
  await field(page, 'Name').fill('Test Field');
  await field(page, 'Reason for the change').fill('First setup');
  await button(page, 'Save').click();
  await expect(saved(page)).toBeVisible();
  await expectNoViolations(page, 'airport settings, saved');

  await page.reload();
  await expect(button(page, 'Edit')).toBeVisible();
  await expectNoViolations(page, 'airport settings, read');

  await button(page, 'Edit').click();
  await expect(field(page, 'Name')).toBeVisible();
  await expectNoViolations(page, 'airport form, edit');
});

test('a worker signs in and moves around with the keyboard alone', async ({ page }) => {
  await page.goto('/');
  await signInByKeyboard(page, administrator);
  await expect(heading(page, 'Operations')).toBeVisible();

  // A first load leaves focus at the top, so the skip link comes first.
  await page.keyboard.press('Tab');
  await expectFocusRing(skipLink(page));
  await page.keyboard.press('Enter');
  await expectFocusRing(page.getByRole('main'));
  await expect(page).toHaveURL('/operations');

  await page.keyboard.press('Shift+Tab');
  await expectFocusRing(link(page, 'Administration'));
  await page.keyboard.press('Enter');
  await expect(page).toHaveURL(airportSettings);
  await expectFocusRing(heading(page, 'Airport settings'));

  await tabTo(page, button(page, 'Set up airport'));
});

test('the airport form is completed with the keyboard alone', async ({ page }) => {
  await page.goto('/');
  await signInByKeyboard(page, administrator);
  await tabTo(page, link(page, 'Administration'));
  await page.keyboard.press('Enter');
  await expectFocusRing(heading(page, 'Airport settings'));

  await tabTo(page, button(page, 'Set up airport'));
  await page.keyboard.press('Enter');
  await expectFocusedField(page, field(page, 'ICAO code'));

  // An empty save: the summary takes focus, and each entry leads to its field.
  await tabTo(page, button(page, 'Save'));
  await page.keyboard.press('Enter');
  const summary = page.getByRole('alert', { name: 'There is a problem' });
  await expectFocusRing(summary);
  await tabTo(page, summary.getByRole('link').first());
  await page.keyboard.press('Enter');
  await expectFocusedField(page, field(page, 'ICAO code'));

  await page.keyboard.type('ktst');
  await page.keyboard.press('Tab');
  await expectFocusedField(page, field(page, 'Name'));
  await page.keyboard.type('Test Field');
  await page.keyboard.press('Tab');
  await expectFocusedField(page, field(page, 'IATA code'));
  await page.keyboard.type('tst');
  await page.keyboard.press('Tab');
  await expectFocusedField(page, timezone(page));
  await page.keyboard.type('America/Chicago');
  await page.keyboard.press('ArrowDown');
  await page.keyboard.press('Enter');
  await expect(timezone(page)).toHaveValue('America/Chicago');
  await expectFocusedField(page, timezone(page));
  await page.keyboard.press('Tab');
  await expectFocusedField(page, field(page, 'Reason for the change'));
  await page.keyboard.type('First setup');
  await tabTo(page, button(page, 'Save'));
  await page.keyboard.press('Enter');
  await expect(saved(page)).toBeVisible();
  await expectFocusRing(heading(page, 'Airport settings'));

  await tabTo(page, button(page, 'Edit'));
  await page.keyboard.press('Enter');
  await expectFocusedField(page, field(page, 'Name'));
  await tabTo(page, button(page, 'Cancel'));
  await page.keyboard.press('Enter');
  await expectFocusRing(heading(page, 'Airport settings'));
});

test('a worker signs out with the keyboard alone', async ({ page }) => {
  await page.goto('/');
  await signInByKeyboard(page, administrator);

  await tabTo(page, button(page, 'Sign out'));
  await page.keyboard.press('Enter');

  await expect(heading(page, 'Signed out')).toBeVisible();
  // The path changed, so focus belongs on the new page's heading.
  await expectFocusRing(heading(page, 'Signed out'));
});

test('an ended session moves focus to the sign-in screen', async ({ page }) => {
  await page.goto('/');
  await signInByKeyboard(page, administrator);
  await tabTo(page, link(page, 'Administration'));

  expireSessions(administrator);
  await page.keyboard.press('Enter');

  await expect(heading(page, 'Sign-in required')).toBeVisible();
  await expectFocusRing(heading(page, 'Sign-in required'));
});
