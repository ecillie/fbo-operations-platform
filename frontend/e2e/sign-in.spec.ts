import { expect, test } from '@playwright/test';

import realm from '../../backend/keycloak/fbo-local-realm.json' with { type: 'json' };

const [user] = realm.users;

test('a worker signs in through Keycloak', async ({ page }) => {
  await page.goto('/');
  await page.getByRole('link', { name: 'Sign in' }).click();

  await page.getByRole('textbox', { name: 'Username or email' }).fill(user.username);
  await page.getByRole('textbox', { name: 'Password' }).fill(user.credentials[0].value);
  await page.getByRole('button', { name: 'Sign In' }).click();

  await expect(page).toHaveURL('/operations');
  await expect(page.getByRole('heading', { name: 'Operations' })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Sign out' })).toBeVisible();
});
