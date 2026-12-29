import { expect, type Page, test } from '@playwright/test';

import { changeRole, resetDatabase, revokeSessions, seedWorker } from './support/db';
import { administrator, changingWorker, nonAdministrator, signIn } from './support/users';

const airportSettings = '/administration/airport-settings';

test.beforeEach(() => {
  resetDatabase();
});

const heading = (page: Page, name: string) => page.getByRole('heading', { name });

const administrationLink = (page: Page) => page.getByRole('link', { name: 'Administration' });

/** What the browser fires when the worker comes back to the window, which reads the session. */
async function returnToWindow(page: Page) {
  // A string, because the specs are typed without the DOM.
  await page.evaluate("window.dispatchEvent(new Event('focus'))");
}

test('a worker without access is told they cannot use administration', async ({ page }) => {
  seedWorker(nonAdministrator, 'OPERATOR');
  await page.goto('/');
  await signIn(page, nonAdministrator);
  await expect(administrationLink(page)).toBeHidden();

  for (const address of ['/administration', airportSettings]) {
    await page.goto(address);

    await expect(heading(page, 'Access denied')).toBeVisible();
    await expect(page.getByText('You do not have permission to see this page.')).toBeVisible();
    await expect(page).toHaveURL(address);
    await expect(heading(page, 'Airport settings')).toBeHidden();
  }
  expect((await page.request.get('/api/v1/airport-settings')).status()).toBe(403);
});

test('a role change applies to the open page without signing in again', async ({ page }) => {
  seedWorker(changingWorker, 'OPERATOR');
  await page.goto('/');
  await signIn(page, changingWorker);
  await page.goto(airportSettings);
  await expect(heading(page, 'Access denied')).toBeVisible();

  changeRole(changingWorker, 'ADMINISTRATOR');
  await returnToWindow(page);

  await expect(heading(page, 'Airport settings')).toBeVisible();
  await expect(page.getByRole('button', { name: 'Set up airport' })).toBeVisible();
  await expect(administrationLink(page)).toBeVisible();

  changeRole(changingWorker, 'OPERATOR');
  await returnToWindow(page);

  await expect(heading(page, 'Access denied')).toBeVisible();
  await expect(page.getByRole('button', { name: 'Set up airport' })).toBeHidden();
  await expect(administrationLink(page)).toBeHidden();
  await expect(page.getByRole('button', { name: 'Sign out' })).toBeVisible();
});

test('a revoked session is signed out on its next action', async ({ page }) => {
  await page.goto('/');
  await signIn(page, administrator);
  await administrationLink(page).click();
  await page.getByRole('button', { name: 'Set up airport' }).click();
  await page.getByRole('textbox', { name: 'ICAO code' }).fill('KTST');
  await page.getByRole('textbox', { name: 'Name', exact: true }).fill('Test Field');
  await page.getByRole('combobox', { name: 'Timezone' }).fill('America/Chicago');
  await page.getByRole('option', { name: 'America/Chicago' }).click();
  await page.getByRole('textbox', { name: 'Reason for the change' }).fill('First setup');

  revokeSessions(administrator);
  const save = page.waitForResponse((response) => response.request().method() === 'PUT');
  await page.getByRole('button', { name: 'Save' }).click();

  expect((await save).status()).toBe(401);
  await expect(heading(page, 'Sign-in required')).toBeVisible();
  await expect(page.getByText('Your session ended. Sign in again to continue.')).toBeVisible();

  // The provider still has the worker signed in. The refused save must have changed nothing.
  await page.getByRole('link', { name: 'Sign in' }).click();
  await expect(page).toHaveURL(airportSettings);
  await expect(page.getByText('No airport is set up yet.')).toBeVisible();
});
