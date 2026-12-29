import { expect, type Page, test } from '@playwright/test';

import { changeRole, resetDatabase, seedWorker } from './support/db';
import { administrator, changingWorker, nonAdministrator, signIn } from './support/users';

const airportSettings = '/administration/airport-settings';
const api = '/api/v1/airport-settings';

test.beforeEach(() => {
  resetDatabase();
});

const heading = (page: Page) => page.getByRole('heading', { name: 'Airport settings' });
const field = (page: Page, name: string) => page.getByRole('textbox', { name, exact: true });

async function chooseTimezone(page: Page, zone: string) {
  await page.getByRole('combobox', { name: 'Timezone' }).fill(zone);
  await page.getByRole('option', { name: zone }).click();
}

/** The read view: each value, in the order shown, then the time of the last change. */
async function expectSettings(page: Page, values: string[]) {
  await expect(page.getByRole('definition')).toHaveText([...values, /\d/]);
}

async function setUpAirport(page: Page) {
  await page.getByRole('link', { name: 'Administration' }).click();
  await page.getByRole('button', { name: 'Set up airport' }).click();

  await expect(field(page, 'ICAO code')).toBeFocused();
  await field(page, 'ICAO code').fill('ktst');
  await field(page, 'Name').fill('Test Field');
  await field(page, 'IATA code').fill('tst');
  await chooseTimezone(page, 'America/Chicago');
  await field(page, 'Reason for the change').fill('First setup');
  await page.getByRole('button', { name: 'Save' }).click();

  await expect(page.getByRole('status').filter({ hasText: 'Saved' })).toBeVisible();
  await expect(heading(page)).toBeFocused();
}

const firstSettings = ['KTST', 'Test Field', 'TST', 'America/Chicago'];

test('an administrator sets up the airport and updates it, and both survive a reload', async ({
  page,
}) => {
  await page.goto('/');
  await signIn(page, administrator);
  await setUpAirport(page);
  await expectSettings(page, firstSettings);

  await page.reload();
  await expectSettings(page, firstSettings);

  await page.getByRole('button', { name: 'Edit' }).click();
  await expect(field(page, 'Name')).toBeFocused();
  await expect(field(page, 'ICAO code')).not.toBeEditable();
  await field(page, 'Name').fill('Renamed Field');
  await field(page, 'IATA code').fill('');
  await chooseTimezone(page, 'America/Denver');
  await field(page, 'Reason for the change').fill('Renamed');
  await page.getByRole('button', { name: 'Save' }).click();

  const updated = ['KTST', 'Renamed Field', 'None', 'America/Denver'];
  await expect(page.getByRole('status').filter({ hasText: 'Saved' })).toBeVisible();
  await expect(heading(page)).toBeFocused();
  await expectSettings(page, updated);

  await page.reload();
  await expectSettings(page, updated);
});

test('loading the administration address leaves Tab and Back working', async ({ page }) => {
  await page.goto('/');
  await signIn(page, administrator);
  await expect(page).toHaveURL('/operations');

  await page.goto('/administration');
  await expect(page).toHaveURL(airportSettings);
  await expect(page.getByText('No airport is set up yet.')).toBeVisible();

  await page.keyboard.press('Tab');
  await expect(page.getByRole('link', { name: 'Skip to main content' })).toBeFocused();

  // The redirect replaced its own history entry, so Back does not bounce forward again.
  await page.goBack();
  await expect(page).toHaveURL('/operations');
  await expect(page.getByRole('heading', { name: 'Operations' })).toBeVisible();
});

test('a worker without access cannot read or save the settings', async ({ page }) => {
  seedWorker(nonAdministrator, 'OPERATOR');
  await page.goto('/');
  await signIn(page, nonAdministrator);

  await page.goto(airportSettings);
  await expect(page.getByRole('heading', { name: 'Access denied' })).toBeVisible();
  await expect(heading(page)).toBeHidden();

  // The screen offers no way to save, so the request is made as the app would make it: with this
  // session's token and the app's origin, leaving the role as the only reason to refuse.
  const session = (await (await page.request.get('/api/v1/session')).json()) as {
    data: { csrfToken: string };
  };
  const response = await page.request.put(api, {
    headers: { Origin: new URL(page.url()).origin, 'X-CSRF-Token': session.data.csrfToken },
    data: {
      icaoCode: 'KTST',
      name: 'Test Field',
      iataCode: null,
      timezone: 'America/Chicago',
      reason: 'Not allowed',
    },
  });
  expect(response.status()).toBe(403);
  expect(await response.json()).toMatchObject({ error: { code: 'CAPABILITY_REQUIRED' } });
  expect((await page.request.get(api)).status()).toBe(403);
});

test('a save by a worker who has just lost access changes nothing', async ({ page }) => {
  // The bootstrapped administrator stays, so this one can be demoted.
  seedWorker(changingWorker, 'ADMINISTRATOR');
  await page.goto('/');
  await signIn(page, changingWorker);
  await setUpAirport(page);

  await page.getByRole('button', { name: 'Edit' }).click();
  await field(page, 'Name').fill('Renamed Field');
  await field(page, 'Reason for the change').fill('Renamed');
  changeRole(changingWorker, 'OPERATOR');
  const save = page.waitForResponse((response) => response.request().method() === 'PUT');
  await page.getByRole('button', { name: 'Save' }).click();

  const refusal = await save;
  expect(refusal.status()).toBe(403);
  expect(await refusal.json()).toMatchObject({ error: { code: 'CAPABILITY_REQUIRED' } });
  await expect(page.getByRole('heading', { name: 'Access denied' })).toBeVisible();
  await expect(field(page, 'Name')).toBeHidden();

  changeRole(changingWorker, 'ADMINISTRATOR');
  await page.reload();
  await expectSettings(page, firstSettings);
});
