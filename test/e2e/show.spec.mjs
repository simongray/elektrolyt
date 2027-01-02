import { test, expect, announcement, episodePath, episodes, feedUrl, navLink, showGuid, showPath,
  showTitle, stored, subscribed } from './fixtures.mjs';

// A PNG of 2 by 2 pixels, all blue
const png = Buffer.from(
  'iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAEElEQVR4nGNQcFgARAwQCgAaDgQBwpB3vQAAAABJRU5ErkJggg==',
  'base64');

// The show with artwork, which the test serves in place of the server's
// thumbnails, since the server can't reach a host of the tests
// (artwork.spec.mjs)
async function withArtwork(page, show) {
  show.artwork = { url: 'https://art.example/show.png', type: 'image/png', body: png };
  await page.route(url => url.pathname === '/artwork' || url.hostname === 'art.example',
                   route => route.fulfill({ body: png, contentType: 'image/png' }));
}

// The library keeps only the fullest of an episode's notes once it reads a
// feed, which the page shows, from the feed's document, while a document
// beside it keeps the others, so a refresh of the same feed finds nothing
// changed and writes neither
test('an episode shows its fullest notes, which a refresh finds unchanged', async ({ page }) => {
  const main = page.getByRole('main');
  const feeds = async () => (await stored(page)).filter((name) => name.startsWith('feed-')).sort();

  await page.goto(showPath);
  await main.getByRole('button', { name: `Subscribe to ${showTitle}` }).click();
  await expect(main.getByRole('button', { name: `Unsubscribe from ${showTitle}` })).toBeVisible();
  await subscribed(page);
  await page.goto(episodePath(episodes[0]));
  await expect(main.getByText(`The notes of ${episodes[0].title}, in full.`)).toBeVisible();
  await expect(main.getByText(`A summary of ${episodes[0].title}.`)).toHaveCount(0);

  await navLink(page, 'Library').click();
  const before = await feeds();
  expect(before.map(name => name.includes('.notes.')), 'the feed and its other notes')
    .toEqual([true, false]);
  await main.getByRole('button', { name: 'Check for new episodes' }).click();
  await expect(announcement(page)).toHaveText('No new episodes');
  expect(await feeds()).toEqual(before);
});

test("a show's settings order its episodes and hide the later ones", async ({ page }) => {
  const main = page.getByRole('main');
  const titles = main.getByRole('region', { name: 'Episodes' }).getByRole('heading', { level: 3 });
  const [first, second, third] = episodes;

  await page.goto(showPath);
  await main.getByRole('button', { name: `Subscribe to ${showTitle}` }).click();
  await expect(main.getByRole('button', { name: `Unsubscribe from ${showTitle}` })).toBeVisible();
  await expect(titles).toHaveText([third.title, second.title, first.title]);
  await expect(main.getByRole('switch', { name: 'Hide later episodes' })).toHaveCount(0);

  await main.getByRole('button', { name: 'Settings for this show' }).click();
  await main.getByRole('combobox', { name: 'Episodes' }).selectOption({ label: 'Oldest first' });
  await expect(titles).toHaveText([first.title, second.title, third.title]);
  await expect(main.getByRole('complementary')).toContainText('3 episodes');

  await main.getByRole('switch', { name: 'Hide later episodes' }).check();
  await expect(titles).toHaveText([first.title]);
  await main.getByRole('button', { name: 'Show 2 later episodes' }).press('Enter');
  await expect(titles).toHaveText([first.title, second.title, third.title]);
  await expect(main.getByRole('link', { name: second.title })).toBeFocused();

  await page.reload();
  await expect(titles).toHaveText([first.title], { timeout: 10_000 });
});

test('unsubscribing keeps the page by the URL of its feed', async ({ page }) => {
  const main = page.getByRole('main');
  const subscribe = main.getByRole('button', { name: `Subscribe to ${showTitle}` });
  const unsubscribe = main.getByRole('button', { name: `Unsubscribe from ${showTitle}` });
  const feedInAddress = url => url.searchParams.get('url') === feedUrl;

  await page.goto(showPath);
  await subscribe.click();
  await expect(unsubscribe).toBeVisible();
  await expect(page).not.toHaveURL(feedInAddress);

  await unsubscribe.click();
  await expect(announcement(page)).toHaveText(`Unsubscribed from ${showTitle}`);
  await expect(page).toHaveURL(feedInAddress);
  await expect(page.getByRole('heading', { level: 1, name: showTitle })).toBeVisible();
  await expect(main.getByRole('link', { name: episodes[0].title })).toBeVisible();

  await subscribe.click();
  await expect(announcement(page)).toHaveText(`Subscribed to ${showTitle}`);
  await expect(unsubscribe).toBeVisible();
  await expect(page).not.toHaveURL(feedInAddress);
});

// A link from before names the show by its whole guid, which still opens
// its page, whose address then has the start of the guid alone
test('a link with the whole guid opens the show, and the address takes its start', async ({ page }) => {
  await page.goto(`/show/${showGuid}?url=${encodeURIComponent(feedUrl)}`);
  await expect(page.getByRole('heading', { level: 1, name: showTitle })).toBeVisible();
  await expect(page).toHaveURL(url => url.pathname === `/show/${showGuid.slice(0, 8)}/the-test-show`);
});

// After a reload without the cache's copy from the visit before the
// subscription, the page has the show's feed from the library alone, so
// its episodes stay from the library's copy while the feed is checked
// again, which here fails
test('unsubscribing after a reload keeps the episodes', async ({ page, context }) => {
  const main = page.getByRole('main');
  const unsubscribe = main.getByRole('button', { name: `Unsubscribe from ${showTitle}` });

  await page.goto(showPath);
  await main.getByRole('button', { name: `Subscribe to ${showTitle}` }).click();
  await expect(unsubscribe).toBeVisible();
  await subscribed(page);
  // deleted once the reload closes the page's connection
  await page.evaluate(() => { indexedDB.deleteDatabase('dk.simongray.elektrolyt.cache'); });
  await page.reload();
  await context.route(url => url.pathname === '/proxy' && url.searchParams.get('url') === feedUrl,
    route => route.abort());

  await unsubscribe.click();
  await expect(announcement(page)).toHaveText(`Unsubscribed from ${showTitle}`);
  await expect(main.getByRole('button', { name: `Subscribe to ${showTitle}` })).toBeVisible();
  await expect(page.getByRole('heading', { level: 1, name: showTitle })).toBeVisible();
  await expect(main.getByRole('link', { name: episodes[0].title })).toBeVisible();
});

// A slow load shows rows in the place of the episodes, for the eye alone,
// which breathe unless the listener asks for less motion, while its status
// is for a screen reader alone (ui/loading.cljc)
test('a slow load shows rows in its place, and its status only to a screen reader', async ({ page, show }) => {
  const main = page.getByRole('main');
  const loading = main.getByRole('status').filter({ hasText: 'Loading the show…' });
  const skeleton = main.locator('ol.skeleton-rows');
  const animation = () => skeleton.locator('.show-episode > div').first().evaluate(b => getComputedStyle(b).animationName);
  const release = show.hold();

  await page.emulateMedia({ reducedMotion: 'no-preference' });
  await page.goto(showPath);
  await expect(loading).toHaveClass(/visually-hidden/);
  await expect(skeleton).toHaveAttribute('aria-hidden', 'true');
  expect(await animation()).toBe('breathe');
  await page.emulateMedia({ reducedMotion: 'reduce' });
  expect(await animation()).toBe('none');
  await expect(main.getByRole('listitem')).toHaveCount(0);

  release();
  await expect(main.getByText(`${episodes.length} episodes.`, { exact: true })).not.toHaveClass(/visually-hidden/);
  await expect(skeleton).toHaveCount(0);
});

/**
 * Hold the whole feed's fetch in the `context`, and return the function
 * that releases it. That fetch comes without a Range, and the start of
 * the feed still shows the page.
 */
async function holdWholeFeed(context) {
  let release;
  const held = new Promise(resolve => { release = resolve; });
  await context.route(url => url.pathname === '/proxy' && url.searchParams.get('url') === feedUrl,
    async route => {
      if (!route.request().headers().range) await held;
      await route.fallback();
    });
  return release;
}

// The count has a line of its own from the start, empty to the eye, so a
// press on a link under it doesn't lose the link as the count comes
test('the episodes stay where they are as their count comes', async ({ page, context }) => {
  const main = page.getByRole('main');
  const newest = main.getByRole('link', { name: episodes.at(-1).title });
  const release = await holdWholeFeed(context);

  await page.goto(showPath);
  await expect(newest).toBeVisible();
  const before = await newest.boundingBox();

  release();
  await expect(main.getByText(`${episodes.length} episodes.`, { exact: true })).toBeVisible();
  expect(await newest.boundingBox(), "the newest episode didn't move as the count came").toEqual(before);
});

// The bookmark fills in at once, and pulses while the subscription waits,
// here for the whole feed
test('the bookmark pulses while a subscription works, unless motion is reduced', async ({ page, context }) => {
  const main = page.getByRole('main');
  const bookmark = main.locator('button.bookmark');
  const animation = () => bookmark.locator('svg.icon').evaluate(svg => getComputedStyle(svg).animationName);
  const release = await holdWholeFeed(context);

  await page.emulateMedia({ reducedMotion: 'no-preference' });
  await page.goto(showPath);
  await main.getByRole('button', { name: `Subscribe to ${showTitle}` }).click();
  await expect(bookmark).toHaveClass(/subscribing/);
  expect(await animation()).toBe('pulse');
  await page.emulateMedia({ reducedMotion: 'reduce' });
  expect(await animation()).toBe('none');

  release();
  await expect(main.getByRole('button', { name: `Unsubscribe from ${showTitle}` })).toBeVisible();
  await expect(bookmark).not.toHaveClass(/subscribing/);
});

// Once the page has the whole feed, which its count of episodes says,
// Subscribe turns into Unsubscribe at once, under the second click
test('a double click on Subscribe subscribes once', async ({ page }) => {
  const main = page.getByRole('main');

  await page.goto(showPath);
  await expect(main.getByText(`${episodes.length} episodes.`, { exact: true })).toBeVisible();
  await main.getByRole('button', { name: `Subscribe to ${showTitle}` }).dblclick();
  await expect(announcement(page)).toHaveText(`Subscribed to ${showTitle}`);
  await expect(main.getByRole('button', { name: `Unsubscribe from ${showTitle}` })).toBeVisible();
});

// HTML, section 10.2.4: a worker whose script fails to load fires error at
// its Worker in the page, and never runs
// https://html.spec.whatwg.org/multipage/workers.html#worker-processing-model
test('a worker that failed to load starts again at the next fetch', async ({ page, context }) => {
  const main = page.getByRole('main');
  let loads = 0;
  // a release names it by its content (server/release.clj)
  await context.route(url => /^\/js\/worker(\.[0-9a-f]{16})?\.js$/.test(url.pathname), route =>
    ++loads === 1 ? route.abort() : route.continue());

  // the start of the feed comes without the worker, and the whole feed
  // through it
  await page.goto(showPath);
  await expect(main.getByText("The feed couldn't be fetched.")).toBeVisible();
  await expect(main.getByRole('link', { name: episodes[0].title })).toBeVisible();

  await main.getByRole('button', { name: `Subscribe to ${showTitle}` }).click();
  await expect(announcement(page)).toHaveText(`Subscribed to ${showTitle}`);
  expect(loads).toBe(2);
});

// A line could break on either side of a dot in its text, which left a dot
// at the end of one line or the start of the next. Each fact has a dot
// before it now, and the one that starts a line is cut off (layout.css),
// which a hit test at the dot's place shows.
test("on a phone, an episode's facts wrap with a dot only between two on the same line", async ({ page, show }) => {
  // on a screen narrower than any phone's, where the episode's three
  // facts take two lines, which more facts take on a phone
  const numbered = { guid: 'test-episode-4', title: 'Fourth episode', published: '2026-10-20T08:00:00Z', number: 4 };
  show.publish(numbered);
  await page.setViewportSize({ width: 200, height: 700 });
  await page.goto(episodePath(numbered));
  const main = page.getByRole('main');
  await expect(main.getByLabel('Done')).toBeVisible();
  const facts = await main.locator('.episode-intro > .facts').evaluate(line => {
    const column = line.parentElement.querySelector('.episode-actions').getBoundingClientRect().left;
    return [...line.querySelectorAll(':scope > .fact')].map((fact, i, all) => {
      const box = fact.getBoundingClientRect();
      const dot = parseFloat(getComputedStyle(fact, '::before').inlineSize);
      const hit = document.elementFromPoint(box.left + dot / 2, box.top + box.height / 2);
      return {
        starts: i === 0 || box.left < all[i - 1].getBoundingClientRect().right,
        indent: box.left + dot - column,
        dot: line.contains(hit),
      };
    });
  });
  const starts = facts.filter(fact => fact.starts);
  expect(starts.length, 'the facts take more than one line').toBeGreaterThan(1);
  expect(facts.length).toBeGreaterThan(starts.length);
  for (const fact of facts) {
    expect(fact.dot, 'a dot before the fact, unless it starts a line').toBe(!fact.starts);
  }
  for (const fact of starts) {
    expect(Math.abs(fact.indent), 'each line starts where the buttons below do').toBeLessThan(1);
  }
});

// A checkbox's own size and baseline differ by browser, so a box that went
// by them stood above or below the line of the icon beside it.
test("an episode's Done box stands on the baseline of its facts, as tall as an icon among them", async ({ page }) => {
  await page.goto(episodePath(episodes[0]));
  const box = await page.getByRole('main').getByLabel('Done').evaluate(input => {
    const mark = document.createElement('span');
    mark.style.display = 'inline-block';
    input.closest('.facts').append(mark);
    const baseline = mark.getBoundingClientRect().top;
    mark.remove();
    const { bottom, height } = input.getBoundingClientRect();
    return { below: bottom - baseline, height, words: parseFloat(getComputedStyle(input.parentElement).fontSize) };
  });
  expect(Math.abs(box.below)).toBeLessThan(0.5);
  expect(Math.abs(box.height - 0.8 * box.words)).toBeLessThan(0.5);
});

// A listener knows a show by its artwork, so a phone shows it as a cover
// across the page, between the title and the description. An episode's
// artwork is often its show's again, and smaller. A title takes one line
// or five, so it's across the page, and the facts and the buttons are
// beside the artwork, where they differ by a row at most.
test("on a phone, a show's artwork is a cover across the page below its title, and an episode's is beside its facts and buttons", async ({ page, show }) => {
  await withArtwork(page, show);
  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto(showPath);
  const main = page.getByRole('main');
  const box = selector => main.locator(selector).boundingBox();

  const header = await box('.show-intro');
  const byline = await box('.show-intro > .with-bookmark');
  const cover = await box('.show-intro > img');
  expect([cover.x, cover.width, cover.height].map(Math.round), 'a square across the page')
    .toEqual([header.x, header.width, header.width].map(Math.round));
  expect(cover.y, 'below the title and its byline').toBeGreaterThan(byline.y + byline.height);

  await page.goto(episodePath(episodes[0]));
  await expect(main.getByLabel('Done')).toBeVisible();
  const intro = await box('.episode-intro');
  const title = await box('.episode-intro > hgroup');
  const artwork = await box('.episode-intro > img');
  const facts = await box('.episode-intro > .facts');
  const buttons = await box('.episode-actions');
  expect([title.x, title.width].map(Math.round), 'the title across the page')
    .toEqual([intro.x, intro.width].map(Math.round));
  expect(artwork.y, 'the artwork below it').toBeGreaterThanOrEqual(title.y + title.height);
  expect(Math.abs(facts.y - artwork.y), 'the facts beside the artwork, from its top').toBeLessThan(1);
  expect(buttons.x, 'with the buttons under them, ending no lower than the artwork')
    .toBeGreaterThan(artwork.x + artwork.width);
  expect(buttons.y).toBeGreaterThanOrEqual(facts.y + facts.height);
  expect(buttons.y + buttons.height).toBeLessThanOrEqual(artwork.y + artwork.height + 1);
  const play = await main.getByRole('button', { name: 'Play', exact: true }).boundingBox();

  // the queue buttons are their icons alone there, as in a row of a list,
  // so that the buttons fit one row, and Play keeps its word
  const queueing = main.getByRole('button', { name: /^Play (next|last)$/ });
  const [next, last] = [await queueing.first().boundingBox(), await queueing.last().boundingBox()];
  expect(Math.round(next.width), 'a square').toBe(Math.round(next.height));
  expect(play.width).toBeGreaterThan(1.5 * play.height);
  expect([next.y, last.y].map(Math.round), 'on the row of Play').toEqual([play.y, play.y].map(Math.round));
  await page.setViewportSize({ width: 800, height: 844 });
  expect((await queueing.first().boundingBox()).width, 'and with their words in a wider window')
    .toBeGreaterThan(2 * next.width);
});

test('a header without artwork keeps no column for it, on a phone or a wider screen', async ({ page }) => {
  const main = page.getByRole('main');
  const left = selector => main.locator(selector).evaluate(el => el.getBoundingClientRect().left);
  for (const width of [390, 800]) {
    await page.setViewportSize({ width, height: 844 });
    await page.goto(showPath);
    expect(await left('.show-intro > .with-bookmark'), `a show at ${width}`).toBe(await left('.show-intro'));
    await page.goto(episodePath(episodes[0]));
    await expect(main.getByLabel('Done')).toBeVisible();
    expect(await left('.episode-intro > hgroup'), `an episode at ${width}`).toBe(await left('.episode-intro'));
    expect(await left('.episode-actions')).toBe(await left('.episode-intro'));
  }
});

test('the Details come after the episodes on a phone, and beside them on a wider screen', async ({ page }) => {
  await page.setViewportSize({ width: 375, height: 500 });
  await page.goto(showPath);
  const details = page.getByRole('complementary', { name: 'Details' });

  await expect(details.locator('dt')).toHaveText(['Language', 'Latest episode', 'Schedule']);
  // the website and the feed are links of the line under the title, whose
  // text shows without the tooltip of the icon after it
  const byline = page.getByRole('main').locator('hgroup p');
  await expect(byline.getByRole('link')).toHaveText(['Website', 'Feed'], { useInnerText: true });
  await expect(details.locator('dt').first()).not.toBeInViewport();

  await page.setViewportSize({ width: 1280, height: 800 });
  await expect(details.locator('dt').first()).toBeInViewport();
});

test('Back returns to where the page was left, with the focus on its heading', async ({ page }) => {
  // a phone's height, so that the Show page scrolls
  await page.setViewportSize({ width: 360, height: 480 });
  await page.goto(showPath);
  const main = page.getByRole('main');
  const link = main.getByRole('link', { name: episodes[0].title });
  // the page has its whole feed once it counts the episodes
  await expect(main.getByText('3 episodes.')).toBeVisible();
  await main.evaluate(m => { m.scrollTop = m.scrollHeight; });
  await link.scrollIntoViewIfNeeded();
  const left = await main.evaluate(m => m.scrollTop);
  expect(left).toBeGreaterThan(0);

  await link.click();
  await expect(main.getByRole('heading', { level: 1, name: episodes[0].title })).toBeFocused();
  await expect.poll(() => main.evaluate(m => m.scrollTop)).toBe(0);

  await page.goBack();
  await expect(main.getByRole('heading', { level: 1, name: showTitle })).toBeFocused();
  await expect.poll(() => main.evaluate(m => m.scrollTop)).toBe(left);

  await page.goForward();
  await expect(main.getByRole('heading', { level: 1, name: episodes[0].title })).toBeFocused();
  await expect.poll(() => main.evaluate(m => m.scrollTop)).toBe(0);
});

// Focus alone scrolls nothing while part of the heading shows. The height
// leaves the Episode page something to scroll as it opens, and the event
// clicks without scrolling to the link.
test('a new page opens at the top, from a page scrolled too little to hide its heading', async ({ page }) => {
  await page.setViewportSize({ width: 360, height: 320 });
  await page.goto(showPath);
  const main = page.getByRole('main');
  await expect(main.getByText('3 episodes.')).toBeVisible();
  await main.evaluate(m => { m.scrollTop = 10; });

  await main.getByRole('link', { name: episodes[0].title }).dispatchEvent('click');
  await expect(main.getByRole('heading', { level: 1, name: episodes[0].title })).toBeFocused();
  await expect.poll(() => main.evaluate(m => m.scrollTop)).toBe(0);
});
