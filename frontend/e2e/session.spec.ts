import { expect, test } from '@playwright/test';

import { expireSessions, resetDatabase } from './support/db';
import { administrator, signIn } from './support/users';

const airportSettings = '/administration/airport-settings';

test.beforeEach(() => {
  resetDatabase();
});

test('an expired session asks for sign-in and returns to the page', async ({ page }) => {
  await page.goto('/');
  await signIn(page, administrator);
  await expect(page).toHaveURL('/operations');

  expireSessions(administrator);
  // The app learns of the expiry from the first request the next page makes.
  await page.getByRole('link', { name: 'Administration' }).click();

  await expect(page.getByRole('heading', { name: 'Sign-in required' })).toBeVisible();
  await expect(page.getByText('Your session ended. Sign in again to continue.')).toBeVisible();

  // The provider still has the worker signed in, so no password is asked for.
  await page.getByRole('link', { name: 'Sign in' }).click();

  await expect(page).toHaveURL(airportSettings);
  await expect(page.getByRole('heading', { name: 'Airport settings' })).toBeVisible();
});

test('after sign-out a protected page asks for sign-in', async ({ page }) => {
  await page.goto('/');
  await signIn(page, administrator);

  await page.getByRole('button', { name: 'Sign out' }).click();
  await expect(page.getByRole('heading', { name: 'Signed out' })).toBeVisible();

  // A fresh load, so that only the server can say there is no session.
  await page.goto(airportSettings);

  await expect(page.getByRole('heading', { name: 'Sign-in required' })).toBeVisible();
  await expect(page.getByRole('link', { name: 'Sign in' })).toBeVisible();
  await expect(page.getByRole('heading', { name: 'Airport settings' })).toBeHidden();
  expect((await page.request.get('/api/v1/session')).status()).toBe(401);
});
