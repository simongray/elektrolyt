import { readFile } from 'node:fs/promises';
import { test, expect, episodePath, episodes, feedUrl, navLink, showPath, showTitle, tab } from './fixtures.mjs';

/** An OPML file of the show, as another podcast app exports it. */
const opml = `<?xml version="1.0" encoding="UTF-8"?>
<opml version="2.0">
  <head><title>From another app</title></head>
  <body><outline type="rss" text="${showTitle}" xmlUrl="${feedUrl}"/></body>
</opml>`;

/** Subscribe to the show from its page, and open Settings from the navigation. */
async function subscribeAndOpenSettings(page) {
  const main = page.getByRole('main');
  await page.goto(showPath);
  await main.getByRole('button', { name: `Subscribe to ${showTitle}` }).click();
  await expect(main.getByRole('button', { name: `Unsubscribe from ${showTitle}` })).toBeVisible();
  await navLink(page, 'Settings').click();
}

test('importing an OPML file subscribes to its shows', async ({ page }) => {
  const main = page.getByRole('main');
  await page.goto('/settings');
  await main.getByLabel('Import from an OPML file').setInputFiles({
    name: 'shows.opml',
    mimeType: 'text/x-opml',
    buffer: Buffer.from(opml),
  });
  await expect(main.getByRole('status').filter({ hasText: 'Subscribed' }))
    .toHaveText('Subscribed to 1 show from the file. Their episodes are on the way.');

  await navLink(page, 'Library').click();
  await expect(main.getByRole('heading', { name: showTitle })).toBeVisible();
});

test('the groups sit in two columns where there is room, and in one on a phone', async ({ page }) => {
  const main = page.getByRole('main');
  const heading = name => main.getByRole('heading', { name, level: 2 }).boundingBox();

  await page.setViewportSize({ width: 1440, height: 900 });
  await page.goto('/settings');
  await expect(main.getByRole('heading', { name: 'This browser' })).toBeVisible();
  // the browser chooses the group that starts the second column, by what
  // the groups hold, so the test finds the columns by where the groups are
  const groups = await main.locator('.settings-group').evaluateAll(groups => groups.map(group => {
    const { left, top, bottom } = group.getBoundingClientRect();
    return {
      left: Math.round(left),
      heading: Math.round(group.querySelector('h2').getBoundingClientRect().top),
      height: bottom - top,
      bottom,
      rights: [...group.querySelectorAll('.setting-control')].map(control => Math.round(control.getBoundingClientRect().right)),
    };
  }));
  const [first, second, ...more] = Object.values(Object.groupBy(groups, group => group.left));
  expect(more, 'two columns').toEqual([]);
  expect(second[0].heading, 'whose first headings are level').toBe(first[0].heading);
  expect(Math.abs(first.at(-1).bottom - second.at(-1).bottom), 'and which end within a group of each other')
    .toBeLessThan(Math.max(...groups.map(group => group.height)));
  expect(new Set(first.flatMap(group => group.rights)).size, 'every control of a column ends on one edge').toBe(1);

  await page.setViewportSize({ width: 320, height: 700 });
  const [narrowAppearance, narrowSearch] = [await heading('Appearance'), await heading('Search')];
  expect(narrowSearch.x).toBe(narrowAppearance.x);
  expect(narrowSearch.y).toBeGreaterThan(narrowAppearance.y);
  expect(await main.evaluate(m => m.scrollWidth <= m.clientWidth), 'with nothing wider than the phone').toBe(true);
  const [label, select] = [await main.getByText('Contrast').boundingBox(), await main.getByLabel('Contrast').boundingBox()];
  expect(select.x, "a select at the end of its label's line").toBeGreaterThan(label.x + label.width);
  expect(Math.abs(select.y + select.height / 2 - label.y - label.height / 2)).toBeLessThan(select.height / 2);
  const title = await main.getByText('Export as an OPML file').boundingBox();
  const button = await main.getByRole('button', { name: 'Export as OPML' }).boundingBox();
  const hint = await main.getByText('A file of the shows in your library').boundingBox();
  expect(button.x, "and a button at the end of its title's line, on the selects' edge").toBeGreaterThan(title.x + title.width);
  expect(Math.round(button.x + button.width)).toBe(Math.round(select.x + select.width));
  expect(hint.y, 'with its hint under them both').toBeGreaterThanOrEqual(button.y + button.height);
  expect(Math.round(hint.width)).toBe(Math.round(button.x + button.width - title.x));
});

test('the keyboard goes down one column and then the other, and finds the file picker', async ({ page }) => {
  const main = page.getByRole('main');
  await page.setViewportSize({ width: 1440, height: 900 });
  await page.goto('/settings');

  await main.getByRole('switch', { name: 'Explicit episodes' }).focus();
  await tab(page);
  await expect(main.getByRole('button', { name: 'Move up Podcast Index' })).toBeFocused();

  await main.getByRole('switch', { name: 'Episodes from drpodcast.nu' }).focus();
  await tab(page);
  await expect(main.getByLabel('Import from an OPML file')).toBeFocused();
  await expect(main.locator('.file-button')).toHaveCSS('outline-style', 'solid');
});

test('a select is a key with its value in the weight of the text, and has a border in more contrast', async ({ page }) => {
  const main = page.getByRole('main');
  const select = main.getByLabel('Skip back');
  const button = main.getByRole('button', { name: 'Export as OPML' });
  const look = locator => locator.evaluate(e => {
    const { backgroundColor, boxShadow, borderTopColor, fontWeight } = getComputedStyle(e);
    return { backgroundColor, boxShadow, borderTopColor, fontWeight };
  });

  await page.goto('/settings');
  await expect(select).toBeVisible();
  const [asSelect, asButton] = [await look(select), await look(button)];
  expect(asSelect.backgroundColor).toBe(asButton.backgroundColor);
  expect(asSelect.boxShadow).toBe(asButton.boxShadow);
  expect(asSelect.borderTopColor).toBe(asButton.borderTopColor);
  expect(Number(asSelect.fontWeight)).toBeLessThan(Number(asButton.fontWeight));

  await main.getByLabel('Contrast').selectOption('More');
  await expect.poll(async () => (await look(select)).borderTopColor, 'in the ink of a rule').not.toBe(asSelect.borderTopColor);
  expect((await look(select)).borderTopColor).toBe((await look(button)).borderTopColor);
});

test('turning a directory off keeps its row, and the focus on its switch', async ({ page }) => {
  const main = page.getByRole('main');
  await page.goto('/settings');
  const fyyd = main.getByRole('switch', { name: 'fyyd' });
  await expect(main.getByRole('button', { name: 'Move up fyyd' })).toBeVisible();

  await fyyd.press('Space');
  await expect(fyyd).not.toBeChecked();
  await expect(fyyd).toBeFocused();
  await expect(main.getByRole('button', { name: 'Move up fyyd' })).toHaveCount(0);
});

test('exporting downloads the subscriptions as OPML', async ({ page }) => {
  await subscribeAndOpenSettings(page);
  const download = page.waitForEvent('download');
  await page.getByRole('main').getByRole('button', { name: 'Export as OPML' }).click();
  const file = await download;
  expect(file.suggestedFilename()).toBe('subscriptions.opml');
  expect(await readFile(await file.path(), 'utf8')).toContain(feedUrl);
});

test('continuous play is a switch', async ({ page }) => {
  await page.goto('/settings');
  const continuous = page.getByRole('main').getByRole('switch', { name: 'Continuous play' });
  await expect(continuous).not.toBeChecked();
  await continuous.check();
  await expect(continuous).toBeChecked();
});

/**
 * The distance of the `heading` from the top of the main content, inside
 * its edge, the margin that a scroll to it leaves above it, and how far
 * the whole page scrolled.
 */
function landing(heading) {
  return heading.evaluate(async h => {
    // once the faces that the page needs are in, which move the text
    await document.fonts.ready;
    const main = h.closest('main');
    return {
      below: h.getBoundingClientRect().top - (main.getBoundingClientRect().top + main.clientTop),
      margin: parseFloat(getComputedStyle(h).scrollMarginTop),
      scrolled: window.scrollY,
    };
  });
}

test('a link to a group of the settings shows it at the top, from another page and on a reload', async ({ page }) => {
  await page.setViewportSize({ width: 375, height: 700 });
  const main = page.getByRole('main');
  const heading = main.getByRole('heading', { name: 'Search', level: 2 });
  await page.goto('/search');
  await main.getByRole('link', { name: 'Change the directories' }).click();
  await expect(page).toHaveURL(/\/settings#search$/);
  await expect(heading).toBeFocused();
  const shown = await landing(heading);
  expect(shown.margin, "room for the heading's ring, 4 px outside it").toBeGreaterThan(4);
  expect(Math.abs(shown.below - shown.margin)).toBeLessThan(1);
  expect(shown.scrolled, 'the main content scrolled, but not the page').toBe(0);

  await page.reload();
  await expect(heading).toBeFocused();
  const reloaded = await landing(heading);
  expect(Math.abs(reloaded.below - reloaded.margin)).toBeLessThan(1);
});

test('the Sync group has only the choice of a way where the server keeps no sync folder', async ({ page }) => {
  await page.goto('/settings');
  const group = page.getByRole('group', { name: 'Sync' });
  await expect(group.getByLabel('Sync through')).toHaveValue('none');
  await expect(group.getByText("This browser doesn't sync.")).toBeVisible();
  await expect(group.getByRole('button')).toHaveCount(0);
  await expect(group.getByRole('textbox')).toHaveCount(0);
});

/** The colour scheme that the page of `page` is in. */
function scheme(page) {
  return page.evaluate(() => getComputedStyle(document.documentElement).colorScheme);
}

test("the colours are the device's, or light or dark as the listener chooses, in the profile", async ({ page }) => {
  await page.emulateMedia({ colorScheme: 'light' });
  await page.goto('/settings');
  const colours = page.getByRole('main').getByLabel('Paper', { exact: true });
  await expect(colours).toHaveValue('auto');
  expect(await scheme(page)).toBe('light dark');
  const themeColor = () => page.locator('meta[name=theme-color]').getAttribute('content');
  const light = await themeColor();

  await colours.selectOption('Dark');
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark');
  expect(await scheme(page), 'dark on a light device').toBe('dark');
  await expect.poll(themeColor, "with the browser's bars in the dark paper's colour").not.toBe(light);

  // dark from the first paint, before the app has restored the library
  await page.reload({ waitUntil: 'domcontentloaded' });
  expect(await page.evaluate(() => document.documentElement.dataset.theme)).toBe('dark');
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark');
  await page.getByRole('main').getByLabel('Paper', { exact: true }).selectOption('Automatic');
  await expect(page.locator('html')).not.toHaveAttribute('data-theme');
  expect(await page.evaluate(() => localStorage.getItem('dk.simongray.elektrolyt.theme'))).toBeNull();
});

test("E-paper is this browser's own choice, with more contrast and without the settings of colour", async ({ page }) => {
  await page.goto('/settings');
  const main = page.getByRole('main');
  await expect(main).not.toHaveAttribute('aria-busy', 'true');
  await main.getByLabel('Paper', { exact: true }).selectOption('E-paper');
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'paper');
  await expect(page.locator('html')).toHaveAttribute('data-contrast', 'more');
  await expect(main.getByLabel('Contrast')).toHaveCount(0);
  await expect(main.getByRole('switch', { name: 'Colours from the artwork' })).toHaveCount(0);

  // e-paper from the first paint, and still the choice once the app has
  // restored the library, whose profile knows nothing of it
  await page.reload({ waitUntil: 'domcontentloaded' });
  expect(await page.evaluate(() => document.documentElement.dataset.theme)).toBe('paper');
  await expect(main.getByLabel('Paper', { exact: true })).toHaveValue('paper');
  await main.getByLabel('Paper', { exact: true }).selectOption('Light');
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'light');
  await expect(page.locator('html')).not.toHaveAttribute('data-contrast');
  await expect(main.getByLabel('Contrast')).toHaveValue('auto');
});

/** The colour of the link to Search in the navigation of `page`. */
function linkColour(page) {
  return navLink(page, 'Search').evaluate(a => getComputedStyle(a).color);
}

test('more contrast follows the device, or the listener, and darkens the labels', async ({ page }) => {
  await page.emulateMedia({ colorScheme: 'light', contrast: 'no-preference' });
  await page.goto('/settings');
  // the frame as the app starts has a navigation of its own, which goes
  await expect(page.getByRole('main')).not.toHaveAttribute('aria-busy', 'true');
  const standard = await linkColour(page);

  // before a reload, since Firefox's emulation doesn't restyle a page that
  // has loaded
  await page.emulateMedia({ colorScheme: 'light', contrast: 'more' });
  await page.reload();
  await expect.poll(() => linkColour(page), 'as the device asks').not.toBe(standard);

  await page.getByRole('main').getByLabel('Contrast').selectOption('Standard');
  await expect(page.locator('html')).toHaveAttribute('data-contrast', 'standard');
  await expect.poll(() => linkColour(page), 'unless the listener chose the standard').toBe(standard);

  await page.reload({ waitUntil: 'domcontentloaded' });
  expect(await page.evaluate(() => document.documentElement.dataset.contrast), 'from the first paint').toBe('standard');
});

// colors_test has what the switch does to the colours, since the show of
// these tests has no artwork
test('the colours from the artwork are a switch that the profile keeps', async ({ page }) => {
  await page.goto('/settings');
  const colours = page.getByRole('main').getByRole('switch', { name: 'Colours from the artwork' });
  await expect(colours).toBeChecked();
  await colours.uncheck();
  await expect(colours).not.toBeChecked();
  await page.reload();
  await expect(colours).not.toBeChecked();
});

/** Whether the links to Search and the Library in the navigation of `page` have the same colour. */
async function labelsAlike(page) {
  const [search, library] = await Promise.all(['Search', 'Library'].map(t => navLink(page, t).evaluate(a => getComputedStyle(a).color)));
  return search === library;
}

test("the navigation's colours are a page's, the player's, or none, which leaves its labels in the same ink", async ({ page }) => {
  await page.goto('/settings');
  // the frame as the app starts has a navigation of its own, which goes
  await expect(page.getByRole('main')).not.toHaveAttribute('aria-busy', 'true');
  expect(await labelsAlike(page), 'a colour for each page').toBe(false);
  const colours = page.getByRole('main').getByLabel('Colours in the navigation');
  await colours.selectOption('By player');
  await expect(page.locator('.shell')).toHaveAttribute('data-palette', 'player');
  await expect.poll(() => labelsAlike(page), "or the player's colour, the same for every page").toBe(true);
  await colours.selectOption('Colour-blind');
  await expect(page.locator('.shell')).toHaveAttribute('data-palette', 'color-blind');
  expect(await labelsAlike(page), 'or one for colour blindness').toBe(false);
  await colours.selectOption('None');
  await expect.poll(() => labelsAlike(page)).toBe(true);
});

test("the player's colour is opposite the artwork's, or the artwork's own", async ({ page }) => {
  await page.goto('/settings');
  await expect(page.getByRole('main')).not.toHaveAttribute('aria-busy', 'true');
  await expect(page.locator('.shell')).toHaveAttribute('data-player-color', 'opposite');
  await page.getByRole('main').getByLabel('Player colour').selectOption("The artwork's own");
  await expect(page.locator('.shell')).toHaveAttribute('data-player-color', 'own');
});

test('the lock screen follows the choice of what next and previous go to', async ({ page }) => {
  // the handlers that the page gives the lock screen, the last of each
  await page.addInitScript(() => {
    window.handlers = {};
    if (!window.MediaSession) return;
    const set = MediaSession.prototype.setActionHandler;
    MediaSession.prototype.setActionHandler = function (action, handler) {
      window.handlers[action] = Boolean(handler);
      return set.call(this, action, handler);
    };
  });
  await page.goto(episodePath(episodes[0]));
  await page.getByRole('main').getByRole('button', { name: 'Play', exact: true }).click();
  const next = () => page.evaluate(() => window.handlers.nexttrack ?? false);
  await expect.poll(() => page.evaluate(() => Object.keys(window.handlers).length)).toBeGreaterThan(0);
  expect(await next(), 'none for an episode without chapters').toBe(false);

  await navLink(page, 'Settings').click();
  await page.getByRole('main').getByLabel('Next and previous on the lock screen go to')
    .selectOption({ label: 'Queue' });
  await expect.poll(next, 'once they go to the queue, while the episode plays').toBe(true);
});
