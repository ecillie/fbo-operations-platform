import { type Browser, expect, type Page } from '@playwright/test';

import realm from '../../../backend/keycloak/fbo-local-realm.json' with { type: 'json' };

export interface TestUser {
  subject: string;
  username: string;
  password: string;
  firstName: string;
  lastName: string;
  email: string;
}

function realmUser(username: string): TestUser {
  const user = realm.users.find((candidate) => candidate.username === username);
  const credential = user?.credentials[0];
  if (!user || !credential) {
    throw new Error(`The realm file has no user ${username} with a password`);
  }
  const { id, firstName, lastName, email } = user;
  return { subject: id, username, password: credential.value, firstName, lastName, email };
}

// Bootstrapped by stack.sh, so it is a worker in every known state.
export const administrator = realmUser('fbo-test-user');
// These two are workers only after seedWorker.
export const nonAdministrator = realmUser('fbo-test-operator');
export const changingWorker = realmUser('fbo-test-colleague');

/** Signs in from a page that shows the "Sign in" link, with no session at the provider. */
export async function signIn(page: Page, user: TestUser): Promise<void> {
  await page.getByRole('link', { name: 'Sign in' }).click();
  await page.getByRole('textbox', { name: 'Username or email' }).fill(user.username);
  await page.getByRole('textbox', { name: 'Password' }).fill(user.password);
  await page.getByRole('button', { name: 'Sign In' }).click();
  await expect(page.getByRole('button', { name: 'Sign out' })).toBeVisible();
}

/**
 * Signs in from a browser context of its own, so that several workers can be signed in at once.
 * The caller closes it with `page.context().close()`.
 */
export async function signInApart(browser: Browser, user: TestUser): Promise<Page> {
  const context = await browser.newContext();
  const page = await context.newPage();
  await page.goto('/');
  await signIn(page, user);
  return page;
}
