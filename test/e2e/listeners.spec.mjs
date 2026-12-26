// Several listeners on one server. A proxy in front of the server names each
// listener in a header, which the tests send themselves. Each listener has a
// sync folder of their own on the server, and a library of their own in a
// browser that they share.

import { test, expect, navLink, serve, showPath, showTitle, subscribed } from './fixtures.mjs';

/** The header in which the proxy would name the listener `name`. */
const named = name => ({ 'x-listener': name });

/** The server that tells its listeners apart, for the browser of the test. */
const originOf = testInfo =>
  `http://localhost:${JSON.parse(process.env.E2E_LISTENER_PORTS)[testInfo.project.name]}`;

/** The Sync group of Settings in the `page`. */
function syncGroup(page) {
  return page.getByRole('group', { name: 'Sync' });
}

/** The heading of the show among the shows of the Library page in the `page`. */
function showInLibrary(page) {
  return page.getByRole('region', { name: 'Shows' }).getByRole('heading', { name: showTitle });
}

/** Subscribe to the show in the `page`, and wait for the subscription's save. */
async function subscribe(page, origin) {
  await page.goto(origin + showPath);
  await page.getByRole('main').getByRole('button', { name: `Subscribe to ${showTitle}` }).click();
  await subscribed(page);
}

/** Open Settings in the `page` and sync, as the listener `name`. */
async function sync(page, origin, name) {
  await page.goto(`${origin}/settings`);
  const group = syncGroup(page);
  await expect(group.getByText(`keeps for ${name}`)).toBeVisible();
  await group.getByRole('button', { name: 'Sync now' }).click();
  await expect(group.getByRole('status')).toHaveText('Synced.');
}

test('each listener syncs with their own devices alone', async ({ browser, show }, testInfo) => {
  test.setTimeout(90_000);
  const origin = originOf(testInfo);
  /** A page in a browser of its own, behind the proxy as the listener `name`. */
  const device = async name => {
    const context = await browser.newContext({ extraHTTPHeaders: named(name) });
    await serve(context, show);
    return context.newPage();
  };

  // Alice subscribes on one device, and her other device has the show
  const first = await device('alice@example.com');
  await subscribe(first, origin);
  await sync(first, origin, 'alice@example.com');
  const second = await device('alice@example.com');
  await sync(second, origin, 'alice@example.com');
  await expect(syncGroup(second).getByRole('button', { name: /^Remove / })).toHaveCount(1);
  await navLink(second, 'Library').click();
  await expect(showInLibrary(second)).toBeVisible();

  // Bob's device has neither her show nor her devices
  const bobs = await device('bob@example.com');
  await sync(bobs, origin, 'bob@example.com');
  await expect(syncGroup(bobs).getByRole('button', { name: /^Remove / })).toHaveCount(0);
  await navLink(bobs, 'Library').click();
  await expect(bobs.getByRole('main').getByRole('heading', { name: 'Library' })).toBeVisible();
  await expect(showInLibrary(bobs)).toHaveCount(0);
  for (const page of [first, second, bobs]) await page.context().close();
});

test('a browser keeps a library for each listener who uses it', async ({ browser, show }, testInfo) => {
  test.setTimeout(90_000);
  const origin = originOf(testInfo);
  const context = await browser.newContext({ extraHTTPHeaders: named('carol@example.com') });
  await serve(context, show);
  const page = await context.newPage();

  // Carol subscribes and syncs
  await subscribe(page, origin);
  await sync(page, origin, 'carol@example.com');

  // Dave logs in at the proxy. The open page still holds Carol's library,
  // which the server doesn't take into his folder
  await context.setExtraHTTPHeaders(named('dave@example.com'));
  await syncGroup(page).getByRole('button', { name: 'Sync now' }).click();
  await expect(syncGroup(page).getByRole('status')).toHaveText("Couldn't sync.");

  // at the next page, the browser loads a library of his own
  await page.goto(`${origin}/settings`);
  await expect(syncGroup(page).getByText('keeps for dave@example.com')).toBeVisible();
  await navLink(page, 'Library').click();
  await expect(page.getByRole('main').getByRole('heading', { name: 'Library' })).toBeVisible();
  await expect(showInLibrary(page)).toHaveCount(0);

  // and Carol finds hers as she left it
  await context.setExtraHTTPHeaders(named('carol@example.com'));
  await page.goto(`${origin}/settings`);
  await expect(syncGroup(page).getByText('keeps for carol@example.com')).toBeVisible();
  await navLink(page, 'Library').click();
  await expect(showInLibrary(page)).toBeVisible();
  await context.close();
});
