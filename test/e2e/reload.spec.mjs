// What the player has after a reload: the episode that the listener played
// last, once the library is saved with it. Play starts that save, and a
// page that reloads before it's written opens with the episode before
// (the TODO at save! in library.cljs), so the test waits for it. The show
// is subscribed, so that the library has its episodes.

import { test, expect, episodePath, episodes, playsPast, saved, showPath, showTitle, subscribed } from './fixtures.mjs';

/** The title of the episode in the player of `page`. */
function playerTitle(page) {
  return page.getByRole('region', { name: 'Player' }).locator('.player-title p').first();
}

test('the player keeps the episode played last over a reload', async ({ page }) => {
  const main = page.getByRole('main');

  await page.goto(showPath);
  await main.getByRole('button', { name: `Subscribe to ${showTitle}` }).click();
  await expect(main.getByRole('button', { name: `Unsubscribe from ${showTitle}` })).toBeVisible();
  await subscribed(page);

  await page.goto(episodePath(episodes[0]));
  await main.getByRole('button', { name: 'Play', exact: true }).click();
  await expect(playerTitle(page)).toHaveText(episodes[0].title);
  await playsPast(page, 1);

  await page.goto(episodePath(episodes[1]));
  await main.getByRole('button', { name: 'Play', exact: true }).click();
  await expect(playerTitle(page)).toHaveText(episodes[1].title);
  await saved(page, episodes[1].guid);

  await page.reload();
  await expect(playerTitle(page)).toHaveText(episodes[1].title);
});
