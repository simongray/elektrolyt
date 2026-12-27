// The shell around every page: the header, the navigation and the player.

import { test, expect, navLink, showPath, showTitle } from './fixtures.mjs';

/** Where the main content starts, and how wide the rail is, on the `page`. */
function shell(page) {
  return page.evaluate(() => [
    document.querySelector('main').getBoundingClientRect().left,
    document.querySelector('.shell > nav').getBoundingClientRect().width,
  ]);
}

test('the rail keeps its width from page to page, so the content stays put', async ({ page }) => {
  await page.setViewportSize({ width: 1280, height: 800 });
  await page.goto('/');
  // the app renders the shell after the page has loaded, which on a slow
  // runner comes after the font
  await expect(page.getByRole('main')).toBeVisible();
  // Charis, in place of the Charter that stands in while it loads, whose
  // small caps the browser makes up narrower; fonts.ready alone can come
  // before Firefox asks for it
  await page.evaluate(() => document.fonts.load('1rem Charis').then(() => document.fonts.ready));
  const first = await shell(page);
  for (const title of ['Library', 'Search', 'Settings', 'Home']) {
    await navLink(page, title).click();
    await expect(navLink(page, title)).toHaveAttribute('aria-current', 'page');
    expect(await shell(page), title).toEqual(first);
  }
});

test('the first heading lies as far under the title on every page', async ({ page }) => {
  const main = page.getByRole('main');
  const spaceAbove = async name => {
    const heading = main.getByRole('heading', { name, level: 2 });
    await expect(heading).toBeVisible();
    const [title, box] = [await main.getByRole('heading', { level: 1 }).boundingBox(), await heading.boundingBox()];
    return Math.round(box.y - title.y - title.height);
  };
  await page.setViewportSize({ width: 1440, height: 900 });
  await page.goto(showPath);
  await main.getByRole('button', { name: `Subscribe to ${showTitle}` }).click();
  await expect(main.getByRole('button', { name: `Unsubscribe from ${showTitle}` })).toBeVisible();

  for (const [link, first] of [['Home', 'Up next'], ['Library', 'Inbox'], ['Settings', 'Appearance']]) {
    await navLink(page, link).click();
    expect(await spaceAbove(first), link).toBe(48);
  }
  await page.goto('/queue');
  expect(await spaceAbove('Up next'), 'Queue').toBe(48);
});

test('in a narrow window, the rail shows icons alone, and their titles name them', async ({ page }) => {
  await page.setViewportSize({ width: 700, height: 700 });
  await page.goto('/queue');
  // the page's navigation replaces the frame's as the app starts, and a
  // title of the frame's has no box after that
  await expect(page.getByRole('main')).not.toHaveAttribute('aria-busy', 'true');
  const library = navLink(page, 'Library');
  await expect(library.locator('svg')).toBeVisible();
  expect((await library.locator('.title').boundingBox()).width, 'the title, for a screen reader')
    .toBeLessThanOrEqual(1);
  const [, rail] = await shell(page);
  expect(rail, 'a rail as narrow as its icons').toBeLessThan(80);
});

test('on a phone, a tab shows its icon alone, and its title names it', async ({ page }) => {
  await page.setViewportSize({ width: 375, height: 700 });
  await page.goto('/queue');
  await expect(page.getByRole('main')).not.toHaveAttribute('aria-busy', 'true');
  const library = navLink(page, 'Library');
  await expect(library.locator('svg')).toBeVisible();
  expect((await library.locator('.title').boundingBox()).width, 'the title, for a screen reader')
    .toBeLessThanOrEqual(1);
  await library.click();
  await expect(library).toHaveAttribute('aria-current', 'page');
});

// Safari repaints all of a scroller with a background of its own that
// scrolls with the content, at every step of a scroll (look.css)
test('the grain lies on a paper inside main, as tall as main on a short page', async ({ page }) => {
  await page.goto('/queue');
  await expect(page.getByRole('heading', { name: 'Queue', level: 1 })).toBeVisible();
  const [main, paper, mainHeight, paperHeight] = await page.evaluate(() => {
    const main = document.querySelector('main');
    const paper = main.querySelector(':scope > .paper');
    return [getComputedStyle(main).backgroundImage, getComputedStyle(paper).backgroundImage,
            main.clientHeight, paper.offsetHeight];
  });
  expect(main, 'main without a background').toBe('none');
  expect(paper).toContain('grain');
  expect(paperHeight).toBeGreaterThanOrEqual(mainHeight);
});

test('the frame of the page shows while the app starts, and a tap in it opens that page', async ({ page }) => {
  // what the server offers comes late, so the app starts slowly
  let release;
  const held = new Promise(resolve => { release = resolve; });
  await page.route('**/api/server', async route => {
    await held;
    await route.fallback();
  });
  await page.goto('/library');
  const main = page.getByRole('main');
  await expect(main).toHaveAttribute('aria-busy', 'true');
  await expect(main.getByRole('heading', { level: 1, name: 'Library' })).toBeVisible();
  await expect(navLink(page, 'Library')).toHaveAttribute('aria-current', 'page');
  await expect(page).toHaveTitle('Library – Elektrolyt');

  await page.evaluate(() => { window.loadedOnce = true; });
  const length = await page.evaluate(() => history.length);
  await navLink(page, 'Library').click();
  expect(await page.evaluate(() => history.length), 'nothing for a tap on the page that shows').toBe(length);
  await navLink(page, 'Settings').click();
  await expect(page).toHaveURL(/\/settings$/);
  await expect(main.getByRole('heading', { level: 1, name: 'Settings' })).toBeVisible();
  release();
  await expect(main).not.toHaveAttribute('aria-busy');
  await expect(main.getByRole('heading', { level: 1, name: 'Settings' })).toBeVisible();
  expect(await page.evaluate(() => window.loadedOnce), 'without loading the page again').toBe(true);
});

test("a link to the page that shows adds nothing to the history, as a browser's doesn't", async ({ page }) => {
  await page.goto('/');
  await expect(page.getByRole('main')).not.toHaveAttribute('aria-busy');
  await navLink(page, 'Library').click();
  await expect(navLink(page, 'Library')).toHaveAttribute('aria-current', 'page');
  await navLink(page, 'Library').click();
  await page.goBack();
  await expect(navLink(page, 'Home')).toHaveAttribute('aria-current', 'page');
});

// On an iPhone, a site saved to the Home Screen starts under a blur below
// the status bar, which reached the top of the tabs' icons. No browser
// here draws it, so this keeps what the fix rests on: a sticky bar, whose
// colour Safari takes for the status bar, and room above the icons where
// navigator.standalone says that the page is such an app (theme.js).
test('on a phone the tab bar is sticky, and its icons start lower in an app on the Home Screen', async ({ page, context }) => {
  const bar = p => p.evaluate(() => {
    const nav = document.querySelector('.shell > nav');
    const top = nav.querySelector('.icon').getBoundingClientRect().top - nav.getBoundingClientRect().top;
    return { position: getComputedStyle(nav).position, top };
  });
  await page.setViewportSize({ width: 390, height: 664 });
  await page.goto('/');
  await expect(navLink(page, 'Home')).toBeVisible();
  const inBrowser = await bar(page);
  expect(inBrowser.position).toBe('sticky');

  const app = await context.newPage();
  await app.addInitScript(() => Object.defineProperty(Navigator.prototype, 'standalone', { get: () => true }));
  await app.setViewportSize({ width: 390, height: 664 });
  await app.goto('/');
  await expect(navLink(app, 'Home')).toBeVisible();
  const onHomeScreen = await bar(app);
  expect(onHomeScreen.top, 'below the 23 px that the blur reached').toBeGreaterThanOrEqual(26);
  expect(onHomeScreen.top).toBeGreaterThan(inBrowser.top);
});

// WebKit draws a ring around a heading that takes the focus after a press
// on a link, where Chrome and Firefox draw none, so the app asks for none
// (ui/document.cljs). Without that, this fails in WebKit.
test("a new page's heading shows a focus ring after a key, and none after a press", async ({ page }) => {
  const heading = name => page.getByRole('main').getByRole('heading', { level: 1, name });
  const ringed = name => heading(name).evaluate(h => h.matches(':focus-visible'));
  await page.goto('/');
  await expect(page.getByRole('main')).not.toHaveAttribute('aria-busy');
  await navLink(page, 'Library').click();
  await expect(heading('Library')).toBeFocused();
  expect(await ringed('Library')).toBe(false);
  // a script puts the focus on the link, since Firefox on a Mac tabs to no
  // link unless the system's keyboard navigation is on
  await navLink(page, 'Settings').focus();
  await page.keyboard.press('Enter');
  await expect(heading('Settings')).toBeFocused();
  expect(await ringed('Settings')).toBe(true);
});

test('the bold of the headings and the buttons comes with the page, before they render', async ({ page }) => {
  await page.goto('/');
  await expect(page.getByRole('main').getByRole('heading', { level: 1 })).toBeVisible();
  // a preloaded font's FontFace still loads after the render, so the check
  // is of when the file was asked for, rather than of document.fonts: before
  // the app's script arrived, which no render can come before. Firefox names
  // a preload's initiator other rather than link.
  const started = pattern => page.evaluate(p => performance.getEntriesByType('resource')
    .find(r => new RegExp(p).test(r.name)), pattern);
  await expect.poll(async () => (await started('/Charis-Bold\\.woff2$'))?.startTime).toBeDefined();
  const bold = await started('/Charis-Bold\\.woff2$');
  // a release names it by its content (server/release.clj)
  const script = await started('/js/main(\\.[0-9a-f]{16})?\\.js$');
  expect(bold.startTime).toBeLessThan(script.responseEnd);
});

// the marks that the app makes of its start, which a profile of any build
// finds on the page's timeline
test('the start of the page marks each of its stages, in order', async ({ page }) => {
  await page.goto('/');
  await expect.poll(() => page.evaluate(() => performance.getEntriesByName('startup/painted').length)).toBe(1);
  const at = await page.evaluate(() => Object.fromEntries(
    performance.getEntriesByType('mark')
      .filter(m => m.name.startsWith('startup/'))
      .map(m => [m.name.slice('startup/'.length), m.startTime])));

  for (const [before, after] of [['init', 'frame'], ['frame', 'library-reading'],
                                 ['library-reading', 'library-read'], ['library-read', 'library'],
                                 ['library', 'colors'], ['server', 'colors'],
                                 ['colors', 'page'], ['page', 'painted']]) {
    expect(at[before], `${before} before ${after}`).toBeLessThanOrEqual(at[after]);
  }
});
