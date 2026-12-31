// Parking setup and whole turnarounds, made on screen by a dispatcher.
import { type Browser, expect, type Page, test } from '@playwright/test';

import { resetDatabase } from './support/db';
import { button, dialog, field, heading, link, value } from './support/locators';
import {
  chooseSpot,
  createArea,
  createInboundVisit,
  createSpot,
  follow,
  park,
  signInDispatcher,
} from './support/ramp';

const tail = 'N100TA';

test.beforeEach(() => {
  resetDatabase();
});

// The row of a table that links to the record.
const row = (page: Page, name: string) => page.getByRole('row').filter({ has: link(page, name) });

const signIn = (page: Page, browser: Browser) =>
  signInDispatcher(page, browser, [{ tailNumber: tail, categoryCode: 'TURBOPROP' }]);

/** One area with the spots A1 and A2. */
async function createRamp(page: Page) {
  await createArea(page, 'RAMP', 'Main ramp');
  await createSpot(page, 'Main ramp', 'A1', 'Stand one');
  await createSpot(page, 'Main ramp', 'A2', 'Stand two');
}

test('a dispatcher sets up parking and turns an aircraft around', async ({ page, browser }) => {
  const dispatcher = await signIn(page, browser);
  await createRamp(dispatcher);
  await createInboundVisit(dispatcher, tail);

  await park(dispatcher, tail, 'A1');
  await expect(value(dispatcher, 'A1, Stand one')).toBeVisible();

  await button(dispatcher, 'Change spot').click();
  const move = dialog(dispatcher, `Move ${tail}`);
  await chooseSpot(dispatcher, move, 'A2');
  await button(move, 'Move aircraft').click();
  await expect(move).toBeHidden();
  await expect(value(dispatcher, 'A2, Stand two')).toBeVisible();

  await button(dispatcher, 'Record departure').click();
  const departure = dialog(dispatcher, `Record departure of ${tail}`);
  await expect(
    departure.getByText('Recording the departure ends the visit. This cannot be undone.'),
  ).toBeVisible();
  await button(departure, 'Record departure').click();
  await expect(departure).toBeHidden();
  await expect(value(dispatcher, 'Departed')).toBeVisible();

  await follow(dispatcher, 'Back to active visits', 'Active visits');
  await expect(dispatcher.getByText('No visit is expected, inbound or on the ramp.')).toBeVisible();
  await follow(dispatcher, 'Visit history', 'Visit history');
  await expect(row(dispatcher, tail)).toContainText('Departed');

  await follow(dispatcher, 'Parking', 'Parking');
  await expect(row(dispatcher, 'A1')).toContainText('Not occupied');
  await expect(row(dispatcher, 'A2')).toContainText('Not occupied');

  await dispatcher.context().close();
});

test('passing over the ranked spot asks for a reason', async ({ page, browser }) => {
  const dispatcher = await signIn(page, browser);
  await createRamp(dispatcher);

  await follow(dispatcher, 'Parking', 'Parking');
  await follow(dispatcher, 'A1', 'Stand one');
  await dispatcher.getByRole('combobox', { name: /^New category/ }).click();
  await dispatcher.getByRole('option', { name: 'Turboprop', exact: true }).click();
  await field(dispatcher, 'Rank of the new category').fill('1');
  await button(dispatcher, 'Add').click();
  await expect(field(dispatcher, 'Rank for Turboprop')).toHaveValue('1');

  await createInboundVisit(dispatcher, tail);
  await button(dispatcher, 'Record arrival').click();
  const arrival = dialog(dispatcher, `Record arrival of ${tail}`);
  await arrival.getByRole('combobox', { name: /^Parking spot/ }).click();
  // The ranked spot is free, and the other has no rank for the category.
  await expect(dispatcher.getByRole('option', { name: /^A1,/ })).toContainText('Preferred');
  await dispatcher.getByRole('option', { name: /^A2,/ }).click();
  await expect(arrival.getByText('This choice passes over preferred spot A1.')).toBeVisible();

  await button(arrival, 'Park aircraft').click();
  await expect(arrival.getByRole('alert', { name: 'There is a problem' })).toContainText(
    'Enter why the preferred spot is passed over.',
  );

  await field(arrival, 'Reason for passing over a preferred spot').fill('Stand one is being swept');
  await button(arrival, 'Park aircraft').click();
  await expect(arrival).toBeHidden();
  await expect(value(dispatcher, 'On ramp')).toBeVisible();
  await expect(value(dispatcher, 'A2, Stand two')).toBeVisible();

  await dispatcher.context().close();
});

/** Soft, so that every page and width is checked. */
async function expectNoSidewaysScroll(page: Page, screen: string) {
  // A string, because the specs are typed without the DOM.
  const overflow = await page.evaluate<number>(
    'document.documentElement.scrollWidth - document.documentElement.clientWidth',
  );
  expect.soft(overflow, `${screen}: pixels beyond the window`).toBeLessThanOrEqual(0);
}

test('the parking and visit pages fit phone, tablet and desktop widths', async ({
  page,
  browser,
}) => {
  const dispatcher = await signIn(page, browser);
  await createRamp(dispatcher);
  await createInboundVisit(dispatcher, tail);
  await park(dispatcher, tail, 'A1');
  const visit = dispatcher.url();

  for (const width of [390, 768, 1280]) {
    await dispatcher.setViewportSize({ width, height: 800 });

    await dispatcher.goto('/parking');
    await expect(heading(dispatcher, 'Parking')).toBeVisible();
    // The occupant's name arrives after the spots, and widens its column.
    await expect(row(dispatcher, 'A1')).toContainText(tail);
    await expectNoSidewaysScroll(dispatcher, `parking overview at ${width}`);

    await dispatcher.goto('/visits');
    await expect(heading(dispatcher, 'Active visits')).toBeVisible();
    await expect(row(dispatcher, tail)).toContainText('On ramp');
    await expectNoSidewaysScroll(dispatcher, `visit list at ${width}`);

    await dispatcher.goto(visit);
    await expect(heading(dispatcher, `Visit of ${tail}`)).toBeVisible();
    await expect(value(dispatcher, 'A1, Stand one')).toBeVisible();
    await expect(button(dispatcher, 'Record departure')).toBeVisible();
    await expectNoSidewaysScroll(dispatcher, `visit page at ${width}`);
  }

  await dispatcher.context().close();
});
