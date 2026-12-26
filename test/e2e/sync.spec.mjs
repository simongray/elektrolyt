// Two browsers are two of the listener's devices. Each syncs its library
// through the sync folder that the server keeps at /dav/: as it starts, a
// few seconds after a change, when its page is shown again, and when it's
// hidden with a change that hasn't synced. Between its syncs, a page that's
// visible or playing reads what the other wrote every few seconds. A page
// that plays also writes its position for the other's player.
//
// The test opens a server of its own, with a sync folder for this browser
// alone (playwright.config.mjs), under the full address of each page.

import { test, expect, announcement, episodePath, episodes, feedUrl, navLink, openQueue, playsPast, seemHidden,
  serve, showPath, showTitle, subscribed } from './fixtures.mjs';

const [first] = episodes;

/** The addresses of the documents in the sync folder at the `origin`. */
async function syncDocuments(request, origin) {
  const listing = await request.fetch(`${origin}/dav/`, { method: 'PROPFIND', headers: { Depth: '1' } });
  return [...(await listing.text()).matchAll(/href>([^<]*\/dav\/[^<\/]+)</g)]
    .map(([, path]) => new URL(path, origin).href);
}

/** Delete the documents of the sync folder at the `origin`, e.g. those of an earlier try of the test. */
async function emptySyncFolder(request, origin) {
  for (const url of await syncDocuments(request, origin)) await request.delete(url);
}

/** The profiles in the sync folder at the `origin` as one text, which changes when a device syncs a change. */
async function profiles(request, origin) {
  const urls = (await syncDocuments(request, origin)).filter(url => url.endsWith('.edn'));
  return (await Promise.all(urls.map(async url => (await request.get(url)).text()))).join();
}

/** The seconds that the player's audio element in the `page` is at, or 0 without one. */
function position(page) {
  return page.evaluate(() => document.querySelector('#player audio')?.currentTime ?? 0);
}

test('a second device takes up what the first subscribed to, queued and played', async ({ page, browser, show, request }, testInfo) => {
  test.setTimeout(180_000);
  const origin = `http://localhost:${JSON.parse(process.env.E2E_SYNC_PORTS)[testInfo.project.name]}`;
  await emptySyncFolder(request, origin);

  // the first device subscribes to the show and queues an episode
  const main = page.getByRole('main');
  await page.goto(origin + showPath);
  await main.getByRole('button', { name: `Subscribe to ${showTitle}` }).click();
  await expect(main.getByRole('button', { name: `Unsubscribe from ${showTitle}` })).toBeVisible();
  await subscribed(page);
  await page.goto(origin + episodePath(first));
  await main.getByRole('button', { name: 'Play last' }).click();
  await expect(announcement(page)).toHaveText(`Added ${first.title} to the queue`);

  // A second device syncs as it starts. The first syncs a few seconds
  // after each change, so the second loads again until it has the queue,
  // which is the later of the two changes.
  const errors = [];
  const context = await browser.newContext();
  await serve(context, show);
  const other = await context.newPage();
  other.on('pageerror', error => errors.push(error.message));
  await expect(async () => {
    await other.goto(`${origin}/`);
    await expect(other.getByRole('main').getByRole('link', { name: 'The whole queue' }))
      .toBeVisible({ timeout: 5_000 });
  }).toPass({ timeout: 45_000 });
  await openQueue(other);
  await expect(other.getByRole('main').getByRole('heading', { name: first.title })).toBeVisible();
  await navLink(other, 'Library').click();
  await expect(other.getByRole('region', { name: 'Shows' }).getByRole('heading', { name: showTitle }))
    .toBeVisible();

  // the folder also has the subscriptions as a list for any podcast app
  const list = await request.get(`${origin}/dav/subscriptions.opml`);
  expect(await list.text()).toContain(`xmlUrl="${feedUrl}"`);

  // The second device plays the episode for a while, in a page that loaded
  // with the show's feed, so that its player has the episode. Hiding the
  // page as it plays, e.g. as a phone is locked, syncs its position. The
  // first device's page is hidden meanwhile, so that it reads nothing.
  await seemHidden(page, true);
  await other.reload();
  const player = other.getByRole('region', { name: 'Player' });
  await player.getByRole('button', { name: 'Play', exact: true }).click();
  await playsPast(other, 4);
  const before = await profiles(request, origin);
  await seemHidden(other, true);
  await expect.poll(() => profiles(request, origin), { timeout: 30_000 }).not.toBe(before);

  // And the first device's player, which never played, takes the episode
  // up near there once its page is shown again, while the second plays
  // on. In WebKit on Linux it stays at the start: a paused element there
  // seeks to a position set before its metadata while its duration is
  // still 0, which keeps it at 0.
  if (testInfo.project.name !== 'webkit' || process.platform !== 'linux') {
    await expect(async () => {
      await seemHidden(page, false);
      expect(await position(page)).toBeGreaterThan(1);
    }).toPass({ timeout: 45_000 });
    expect(await position(page)).toBeLessThan(30);
  }

  // The first device's player shows where the episode plays, and its Play
  // here takes it over from where it is. The second device, still hidden,
  // reads that within seconds, pauses, and shows where it plays now.
  await seemHidden(page, false);
  const mine = page.getByRole('region', { name: 'Player' });
  await expect(mine.getByText(/^Playing on /).first()).toBeVisible({ timeout: 45_000 });
  await expect(mine.getByRole('status')).toHaveText(/^Playing on .+\.$/);
  await mine.getByRole('button', { name: 'Play here' }).click();
  await expect(mine.getByRole('button', { name: 'Pause' })).toBeVisible();
  expect(await position(page)).toBeGreaterThan(4);
  await expect(player.getByRole('status')).toHaveText(/^Playing on .+\.$/, { timeout: 45_000 });
  expect(await other.evaluate(() => document.querySelector('#player audio').paused)).toBe(true);

  // and once the first pauses, the second's player goes to where it
  // stopped, so that its Play would go on from there
  await seemHidden(other, false);
  await mine.getByRole('button', { name: 'Pause' }).click();
  const stopped = await position(page);
  await expect(player.getByRole('button', { name: 'Play', exact: true })).toBeVisible({ timeout: 45_000 });
  expect(Math.abs(await position(other) - stopped)).toBeLessThan(2);

  // Settings shows when this browser last synced, and Sync now syncs it
  await page.goto(`${origin}/settings`);
  const group = page.getByRole('group', { name: 'Sync' });
  await expect(group.getByText(/^This browser last synced on /)).toBeVisible();
  await group.getByRole('button', { name: 'Sync now' }).click();
  await expect(group.getByRole('status')).toHaveText('Synced.');

  // the group lists both devices, this one under the name that it gave
  // itself, which the listener then changes
  const name = group.getByLabel('This browser');
  const remove = group.getByRole('button', { name: /^Remove / });
  await expect(name).toHaveValue(/ on /);
  await expect(remove).toHaveCount(1);
  await name.fill('Study');
  await name.blur();

  // it stops syncing, and syncs again as a new device with the same name
  await group.getByRole('button', { name: 'Stop syncing' }).click();
  await expect(group.getByRole('status')).toHaveText('This browser no longer syncs.');
  await group.getByRole('button', { name: 'Sync again' }).click();
  await expect(group.getByRole('status')).toHaveText('Synced.');
  await expect(name).toHaveValue('Study');

  // And it removes the second device. That device's open page reads this
  // within seconds, without a reload, and no longer syncs.
  await remove.click();
  await expect(group.getByRole('status')).toHaveText(/^Removed .+\.$/);
  await expect(remove).toHaveCount(0);
  await group.getByRole('button', { name: 'Sync now' }).click();
  await expect(group.getByRole('status')).toHaveText('Synced.');
  await navLink(other, 'Settings').click();
  await expect(other.getByRole('button', { name: 'Sync again' })).toBeVisible({ timeout: 45_000 });

  expect(errors, 'the errors that the second device threw').toEqual([]);
  await context.close();
});
