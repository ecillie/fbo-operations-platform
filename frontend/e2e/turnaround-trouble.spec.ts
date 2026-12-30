// Arrivals that run into trouble: a spot another dispatcher took, a lost answer and an outage.
import { type APIRequestContext, expect, type Page, test } from '@playwright/test';

import { createInboundVisit, createRamp } from './support/catalog';
import { countArrivals, resetDatabase, seedWorker } from './support/db';
import { button, dialog, heading, link, value } from './support/locators';
import { chooseSpot, follow, park, signInDispatcher } from './support/ramp';
import { changingWorker, signInApart } from './support/users';

const tail = 'N100TA';
const otherTail = 'N200TB';

// The list of all spots and the one ranked for a category, which the picker reads.
const SPOT_LISTS = /\/api\/v1\/parking-spots\?/;
const ARRIVAL = /\/api\/v1\/aircraft-visits\/[^/]+\/arrival$/;
const API = '**/api/**';

test.beforeEach(() => {
  resetDatabase();
});

const turboprop = (tailNumber: string) => ({ tailNumber, categoryCode: 'TURBOPROP' }) as const;

async function read<Found>(request: APIRequestContext, path: string) {
  const response = await request.get(path);
  if (!response.ok()) {
    throw new Error(`GET ${path} answered ${response.status()}`);
  }
  return ((await response.json()) as { data: Found }).data;
}

async function openVisit(page: Page, visitId: string, tailNumber: string) {
  await page.goto(`/visits/${visitId}`);
  await expect(heading(page, `Visit of ${tailNumber}`)).toBeVisible();
}

/** Keeps the matching requests from the server until the returned function is called. */
async function holdRequests(page: Page, address: RegExp) {
  let release = () => {};
  const released = new Promise<void>((resolve) => {
    release = resolve;
  });
  await page.route(address, async (route) => {
    await released;
    await route.continue();
  });
  return release;
}

test('a dispatcher is told that the chosen spot was just taken', async ({ page, browser }) => {
  const first = await signInDispatcher(page, browser, [turboprop(tail), turboprop(otherTail)]);
  seedWorker(changingWorker, 'DISPATCHER');
  const second = await signInApart(browser, changingWorker);
  await expect(heading(second, 'Operations')).toBeVisible();
  await createRamp(page.request);
  await openVisit(first, await createInboundVisit(page.request, tail), tail);
  await openVisit(second, await createInboundVisit(page.request, otherTail), otherTail);

  await button(second, 'Record arrival').click();
  const arrival = dialog(second, `Record arrival of ${otherTail}`);
  await chooseSpot(second, arrival, 'A1');

  // The picker polls and would clear a taken spot before it is sent, so its reads wait.
  const release = await holdRequests(second, SPOT_LISTS);

  await park(first, tail, 'A1');

  await button(arrival, 'Park aircraft').click();
  await expect(arrival.getByRole('alert', { name: 'There is a problem' })).toContainText(
    'Spot A1 was just taken, so the aircraft was not parked. Choose another spot.',
  );
  release();

  await arrival.getByRole('combobox', { name: /^Parking spot/ }).click();
  const taken = second.getByRole('option', { name: /^A1,/ });
  await expect(taken).toContainText('Occupied');
  await expect(taken).toHaveAttribute('aria-disabled', 'true');
  await second.getByRole('option', { name: /^A2,/ }).click();
  await button(arrival, 'Park aircraft').click();
  await expect(arrival).toBeHidden();
  await expect(value(second, 'On ramp')).toBeVisible();
  await expect(value(second, 'A2, Stand two')).toBeVisible();

  await first.context().close();
  await second.context().close();
});

test('retrying an arrival whose answer was lost parks the aircraft once', async ({
  page,
  browser,
}) => {
  const dispatcher = await signInDispatcher(page, browser, [turboprop(tail)]);
  await createRamp(page.request);
  const visitId = await createInboundVisit(page.request, tail);
  await openVisit(dispatcher, visitId, tail);

  await button(dispatcher, 'Record arrival').click();
  const arrival = dialog(dispatcher, `Record arrival of ${tail}`);
  await chooseSpot(dispatcher, arrival, 'A1');

  // The server records the arrival, and the browser never hears of it.
  let recorded: number | undefined;
  await dispatcher.route(
    ARRIVAL,
    async (route) => {
      recorded = (await route.fetch()).status();
      await route.abort();
    },
    { times: 1 },
  );
  await button(arrival, 'Park aircraft').click();
  await expect(arrival.getByText('The change may or may not have happened.')).toBeVisible();
  expect(recorded).toBe(200);
  expect(countArrivals(visitId)).toBe(1);
  await expect(button(arrival, 'Park aircraft')).toBeDisabled();

  const release = await holdRequests(dispatcher, ARRIVAL);
  const retried = dispatcher.waitForResponse(ARRIVAL);
  const retry = button(arrival, 'Retry');
  await retry.click();
  // Checked here because jsdom, unlike a browser, keeps the focus on a disabled button.
  await expect(retry).toHaveAttribute('aria-disabled', 'true');
  await expect(retry).toBeFocused();
  release();
  expect((await retried).headers()['idempotency-replayed']).toBe('true');
  expect(countArrivals(visitId)).toBe(1);
  await expect(arrival).toBeHidden();
  await expect(value(dispatcher, 'On ramp')).toBeVisible();
  await expect(value(dispatcher, 'A1, Stand one')).toBeVisible();

  const parked = await read<{ visitId: string; status: string }[]>(
    page.request,
    '/api/v1/aircraft-visits?parkingSpotCode=A1',
  );
  expect(parked).toMatchObject([{ visitId, status: 'ON_RAMP' }]);
  const spot = await read<{ occupied: boolean }>(page.request, '/api/v1/parking-spots/A1');
  expect(spot.occupied).toBe(true);

  await dispatcher.context().close();
});

test('the visit list recovers from an outage without a reload', async ({ page, browser }) => {
  const dispatcher = await signInDispatcher(page, browser, [turboprop(tail)]);
  await createInboundVisit(page.request, tail);
  // A reload would drop this.
  await dispatcher.evaluate('window.notReloaded = true');

  await dispatcher.route(API, (route) => route.abort());
  await follow(dispatcher, 'Visits', 'Active visits');
  const outage = dispatcher
    .getByRole('alert')
    .filter({ hasText: 'The active visits could not be loaded.' });
  // A failed read is retried twice, with a growing wait, before the page says so.
  await expect(outage).toBeVisible({ timeout: 10_000 });
  await expect(button(outage, 'Retry')).toBeVisible();

  await dispatcher.unroute(API);
  await button(outage, 'Retry').click();
  await expect(link(dispatcher, tail)).toBeVisible();
  await expect(outage).toBeHidden();
  expect(await dispatcher.evaluate<boolean>('window.notReloaded === true')).toBe(true);

  await dispatcher.context().close();
});
