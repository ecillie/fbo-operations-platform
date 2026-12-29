import { expect, test } from '@playwright/test';

import { resetDatabase, seedWorker } from './support/db';
import { administrator, nonAdministrator, signIn } from './support/users';

test.beforeEach(() => {
  resetDatabase();
});

test('a worker signs in through Keycloak', async ({ page }) => {
  await page.goto('/');
  await signIn(page, administrator);

  await expect(page).toHaveURL('/operations');
  await expect(page.getByRole('heading', { name: 'Operations' })).toBeVisible();
});

test('a worker without administration access signs in', async ({ page }) => {
  seedWorker(nonAdministrator, 'OPERATOR');
  await page.goto('/');
  await signIn(page, nonAdministrator);

  await expect(page).toHaveURL('/operations');
  const response = await page.request.get('/api/v1/session');
  expect(await response.json()).toMatchObject({ data: { role: 'OPERATOR' } });
});
