// The shell around every page: the header, the navigation and the player.

import { test, expect, episodePath, episodes, navLink, showPath, showTitle, subscribed, unit } from './fixtures.mjs';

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
    expect(await spaceAbove(first), link).toBe(3 * await unit(page));
  }
  await page.goto('/queue');
  expect(await spaceAbove('Up next'), 'Queue').toBe(3 * await unit(page));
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
  expect((await library.locator('svg').boundingBox()).width, 'an icon alone, of 2 units').toBe(2 * await unit(page));
  const [, rail] = await shell(page);
  expect(rail, 'a rail as narrow as its icons').toBeLessThan(80);
});

// The unit is the root's size, which every other size is a multiple of
// (tokens.css). It follows the window, so that a size looks about as big
// on a desk as in the hand, and a short window, a phone on its side, keeps
// a phone's.
test('the unit follows the window, and sizes follow the unit', async ({ page }) => {
  await page.goto(episodePath(episodes[0]));
  const main = page.getByRole('main');
  const play = main.getByRole('button', { name: 'Play', exact: true });
  await expect(play).toBeVisible();
  const title = () => main.getByRole('heading', { level: 1 }).evaluate(h => parseFloat(getComputedStyle(h).fontSize));
  for (const [width, height, size, step] of [[390, 700, 16, 1.75], [700, 700, 17, 2], [1000, 700, 18, 2],
                                             [1440, 900, 18, 2.375], [1920, 1000, 20, 2.375], [734, 340, 16, 2]]) {
    await page.setViewportSize({ width, height });
    expect(await unit(page), `the unit at ${width} by ${height}`).toBe(size);
    expect(Math.abs((await play.boundingBox()).height - 2.25 * size), 'a button of 2¼ units').toBeLessThan(0.5);
    expect(Math.abs(await title() - step * size), "the title on its step of the type's sizes").toBeLessThan(0.5);
  }
});

// Legge and Bigelow: reading is fluent from an x-height of 0.2° at the eye,
// which is 57.3 times the x-height over the distance, and they give 36 cm
// as a book's distance and 50 cm as a display's. A phone's pixel is about
// 0.166 mm, a laptop's 0.2 mm and a 27-inch monitor's 0.23 mm.
// https://doi.org/10.1167/11.5.8
test('show notes are past the size where reading slows, in every class of window', async ({ page }) => {
  await page.goto(episodePath(episodes[0]));
  const notes = page.getByRole('main').locator('.show-notes');
  await expect(notes).toBeVisible();
  await page.evaluate(() => document.fonts.load('1rem Charis').then(() => document.fonts.ready));
  for (const [width, height, mm, cm] of [[390, 700, 0.166, 36], [700, 700, 0.2, 50], [1000, 700, 0.2, 50], [1920, 1000, 0.23, 50]]) {
    await page.setViewportSize({ width, height });
    const xHeight = await notes.evaluate(el => {
      const x = document.createElement('span');
      x.style.cssText = 'display: inline-block; width: 1ex';
      el.append(x);
      const { width } = x.getBoundingClientRect();
      x.remove();
      return width;
    });
    expect(57.3 * xHeight * mm / (cm * 10), `the angle of the x-height at ${width} px`).toBeGreaterThanOrEqual(0.2);
  }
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

// About is a few lines, so in two columns it goes under the shorter of
// the two lists: an empty queue's text, or the picks beside a queue.
test("in two columns, Home's About is under the shorter list", async ({ page }) => {
  const main = page.getByRole('main');
  const heading = name => main.getByRole('heading', { name, level: 2 }).boundingBox();
  await page.setViewportSize({ width: 1440, height: 900 });
  await page.goto(showPath);
  await main.getByRole('button', { name: `Subscribe to ${showTitle}` }).click();
  await expect(main.getByRole('button', { name: `Unsubscribe from ${showTitle}` })).toBeVisible();
  await subscribed(page);

  await navLink(page, 'Home').click();
  await expect(main.getByText('Nothing in the queue.')).toBeVisible();
  const [queue, picks, about] = [await heading('Up next'), await heading('You might like'), await heading('About')];
  expect(picks.x, 'the picks beside the queue').toBeGreaterThan(queue.x);
  expect(picks.y).toBe(queue.y);
  expect(about.x, "About under an empty queue's text").toBe(queue.x);
  expect(about.y).toBeGreaterThan(queue.y);

  await page.goto(episodePath(episodes[0]));
  await main.getByRole('button', { name: 'Play last', exact: true }).click();
  await navLink(page, 'Home').click();
  await expect(main.getByRole('link', { name: episodes[0].title })).toBeVisible();
  const [besideQueue, underPicks] = [await heading('You might like'), await heading('About')];
  expect(underPicks.x, 'and under the picks beside a queue').toBe(besideQueue.x);
  expect(underPicks.y).toBeGreaterThan(besideQueue.y);
});

// Two columns of a measure are 75 units wide, and a show's article 59.5,
// which is 1,500 and 1,190 px in a window this wide. What's left over goes
// to both sides of them, rather than all to the side away from the rail.
test('in a wide window, a page that stops growing is in the middle of the paper', async ({ page }) => {
  await page.setViewportSize({ width: 2560, height: 1080 });
  const main = page.getByRole('main');
  const margins = selector => main.evaluate((m, s) => {
    const paper = m.querySelector('.paper').getBoundingClientRect();
    const box = m.querySelector(s).getBoundingClientRect();
    return [box.left - paper.left, paper.right - box.right].map(Math.round);
  }, selector);

  await page.goto('/');
  await expect(main.getByRole('heading', { name: 'Up next' })).toBeVisible();
  const [left, right] = await margins('.columns');
  expect(left, 'as much room before the columns as after them').toBe(right);
  expect(left).toBeGreaterThan(200);

  await page.goto(showPath);
  await expect(main.getByRole('heading', { name: showTitle, level: 1 })).toBeVisible();
  const [before, after] = await margins('.with-details');
  expect(before, "and around a show's article").toBe(after);
  expect(before).toBeGreaterThan(left);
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
test('on a phone the tab bar is sticky, and its icons start lower in an app on the Home Screen', async ({ page }) => {
  await page.addInitScript(() => Object.defineProperty(Navigator.prototype, 'standalone', { get: () => true }));
  await page.setViewportSize({ width: 390, height: 664 });
  await page.goto('/');
  await expect(navLink(page, 'Home')).toBeVisible();
  const bar = await page.evaluate(() => {
    const nav = document.querySelector('.shell > nav');
    const top = nav.querySelector('.icon').getBoundingClientRect().top - nav.getBoundingClientRect().top;
    return { position: getComputedStyle(nav).position, top };
  });
  expect(bar.position).toBe('sticky');
  expect(bar.top, 'below the 23 px that the blur reached').toBeGreaterThanOrEqual(26);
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

// Back takes the heading with the focus out of the page, e.g. an episode's,
// and the heading of the page that returns takes the focus over, which is
// a move by a script too. Without the same request, this fails in WebKit.
test('the heading that takes the focus after Back shows no ring after a press', async ({ page }) => {
  const main = page.getByRole('main');
  const heading = name => main.getByRole('heading', { level: 1, name });
  await page.goto(showPath);
  await main.getByRole('link', { name: episodes[0].title }).click();
  await expect(heading(episodes[0].title)).toBeFocused();
  await page.goBack();
  await expect(heading(showTitle)).toBeFocused();
  expect(await heading(showTitle).evaluate(h => h.matches(':focus-visible'))).toBe(false);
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
