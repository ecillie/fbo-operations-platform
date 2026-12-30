// The steps of a dispatcher's work on the ramp, made on screen, and the locators they share with the
// specs.
import { type Browser, expect, type Locator, type Page } from '@playwright/test';

import { type NewAircraft, signInAndCreateAircraft } from './catalog';
import { seedWorker } from './db';
import { nonAdministrator, signInApart } from './users';

export const heading = (page: Page, name: string) =>
  page.getByRole('heading', { name, level: 1, exact: true });
export const button = (scope: Page | Locator, name: string) =>
  scope.getByRole('button', { name, exact: true });
export const link = (page: Page, name: string) => page.getByRole('link', { name, exact: true });
export const field = (scope: Page | Locator, name: string) =>
  scope.getByRole('textbox', { name, exact: true });
export const dialog = (page: Page, name: string) => page.getByRole('dialog', { name, exact: true });
/** A value of a visit's or a spot's data list. */
export const value = (page: Page, text: string) =>
  page.getByRole('definition').filter({ hasText: new RegExp(`^${text}$`) });

/**
 * Follows a link and waits for the level-1 heading of the page it opens. Pages share the names of
 * their fields and buttons, so nothing may be touched while the page before is still shown.
 */
export async function follow(page: Page, name: string, title: string) {
  await link(page, name).click();
  await expect(heading(page, title)).toBeVisible();
}

/**
 * The administrator creates the aircraft on `page`; the dispatcher gets a browser context of their
 * own, which the caller closes with `context().close()`.
 */
export async function signInDispatcher(
  page: Page,
  browser: Browser,
  aircraft: NewAircraft[],
): Promise<Page> {
  await signInAndCreateAircraft(page, aircraft);
  seedWorker(nonAdministrator, 'DISPATCHER');
  const dispatcher = await signInApart(browser, nonAdministrator);
  await expect(heading(dispatcher, 'Operations')).toBeVisible();
  return dispatcher;
}

export async function createArea(page: Page, code: string, name: string) {
  await follow(page, 'Parking', 'Parking');
  await follow(page, 'New area', 'New parking area');
  await field(page, 'Code').fill(code);
  await field(page, 'Name').fill(name);
  await button(page, 'Save').click();
  await expect(heading(page, name)).toBeVisible();
}

export async function createSpot(page: Page, area: string, code: string, name: string) {
  await follow(page, 'Parking', 'Parking');
  await follow(page, 'New spot', 'New parking spot');
  await field(page, 'Code').fill(code);
  await page.getByRole('combobox', { name: /^Area/ }).click();
  await page.getByRole('option', { name: area, exact: true }).click();
  await field(page, 'Name').fill(name);
  await button(page, 'Save').click();
  await expect(heading(page, name)).toBeVisible();
}

/** Creates a visit of the aircraft and marks it inbound, which the arrival needs. */
export async function createInboundVisit(page: Page, tailNumber: string) {
  await follow(page, 'Visits', 'Active visits');
  await follow(page, 'New visit', 'New visit');
  await field(page, 'Tail number').fill(tailNumber);
  // Far ahead, so that the order holds in any airport zone.
  await page.getByLabel(/^Estimated arrival/).fill('2031-03-10T10:00');
  await page.getByLabel(/^Estimated departure/).fill('2031-03-11T10:00');
  await button(page, 'Create visit').click();
  await expect(heading(page, `Visit of ${tailNumber}`)).toBeVisible();

  await button(page, 'Mark inbound').click();
  await expect(value(page, 'Inbound')).toBeVisible();
}

/** Chooses a spot in the open arrival or move form. */
export async function chooseSpot(page: Page, form: Locator, code: string) {
  await form.getByRole('combobox', { name: /^Parking spot/ }).click();
  await page.getByRole('option', { name: new RegExp(`^${code},`) }).click();
}

/** Parks the aircraft of the open visit page, arriving at the time the form offers, which is now. */
export async function park(page: Page, tailNumber: string, code: string) {
  await button(page, 'Record arrival').click();
  const arrival = dialog(page, `Record arrival of ${tailNumber}`);
  await chooseSpot(page, arrival, code);
  await button(arrival, 'Park aircraft').click();
  await expect(arrival).toBeHidden();
  await expect(value(page, 'On ramp')).toBeVisible();
}
