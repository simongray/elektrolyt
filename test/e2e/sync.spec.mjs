// Two browsers are two of the listener's devices. Each syncs its library
// through the sync folder that the server keeps at /dav/: as it starts, a
// few seconds after a change, and when its page is shown again.
//
// The test opens a server of its own, with a sync folder for this browser
// alone (playwright.config.mjs), under the full address of each page.

import { test, expect, announcement, episodePath, episodes, navLink, openQueue, playsPast, serve, showPath,
  showTitle, subscribed } from './fixtures.mjs';

const [first] = episodes;

/** Delete the documents of the sync folder at the `origin`, e.g. those of an earlier try of the test. */
async function emptySyncFolder(request, origin) {
  const listing = await request.fetch(`${origin}/dav/`, { method: 'PROPFIND', headers: { Depth: '1' } });
  const paths = [...(await listing.text()).matchAll(/href>([^<]*\/dav\/[^<\/]+)</g)].map(([, path]) => path);
  for (const path of paths) await request.delete(new URL(path, origin).href);
}

/** The seconds that the player's audio element in the `page` is at, or 0 without one. */
function position(page) {
  return page.evaluate(() => document.querySelector('#player audio')?.currentTime ?? 0);
}

test('a second device takes up what the first subscribed to, queued and played', async ({ page, browser, show, request }, testInfo) => {
  test.setTimeout(120_000);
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
  // after each change, so the second starts again until it meets the
  // queue, the later of the two.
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

  // the second device plays the episode for a while, in a page that loaded
  // with the show's feed, so that its player has the episode
  await other.reload();
  const player = other.getByRole('region', { name: 'Player' });
  await player.getByRole('button', { name: 'Play', exact: true }).click();
  await playsPast(other, 4);
  await player.getByRole('button', { name: 'Pause' }).click();

  // And the first device's player, which never played, takes the episode
  // up near there once its page is shown again. In WebKit on Linux it stays
  // at the start: a paused element there seeks to a position set before
  // its metadata while its duration is still 0, which keeps it at 0.
  if (testInfo.project.name !== 'webkit' || process.platform !== 'linux') {
    await expect(async () => {
      await page.evaluate(() => document.dispatchEvent(new Event('visibilitychange')));
      expect(await position(page)).toBeGreaterThan(1);
    }).toPass({ timeout: 45_000 });
    expect(await position(page)).toBeLessThan(30);
  }

  // Settings says when this browser last synced, and syncs it at a press
  await page.goto(`${origin}/settings`);
  const group = page.getByRole('group', { name: 'Sync' });
  await expect(group.getByText(/^This browser last synced on /)).toBeVisible();
  await group.getByRole('button', { name: 'Sync now' }).click();
  await expect(group.getByRole('status')).toHaveText('Synced.');

  expect(errors, 'the errors that the second device threw').toEqual([]);
  await context.close();
});
