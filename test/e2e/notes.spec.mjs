// The show notes of an episode in plain text, with a show of their own
// beside the fixtures' show. The route of the test answers the proxy's
// request for its feed before those of the fixtures, which answer the rest.

import { createHash } from 'node:crypto';
import { test, expect } from './fixtures.mjs';

const guid = '66666666-6666-5666-8666-666666666666';
const feedUrl = `https://feeds.example/${guid}.xml`;
const itemGuid = `${guid}-0`;

const prose = 'For more than a hundred years a ferry has sailed between the two islands, '
  + 'and now a bridge is to take its place.';

/** Notes with one newline after each line, like DR's. */
const notes = [
  prose,
  'Host: Mette Friis.',
  'Producer: Anders Lund.',
  'Questions:',
  '1. Who owns the view?',
  '2. Is a bridge a road?',
  '-----',
  'More at https://example.org/more.',
].join('\n');

const rss = `<?xml version="1.0" encoding="UTF-8"?>
<rss version="2.0"
     xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"
     xmlns:podcast="https://podcastindex.org/namespace/1.0">
  <channel>
    <title>Plain Notes</title>
    <link>https://show.example/${guid}</link>
    <description>A show for the test of notes in plain text.</description>
    <language>en</language>
    <podcast:guid>${guid}</podcast:guid>
    <item>
      <guid isPermaLink="false">${itemGuid}</guid>
      <title>The last ferry</title>
      <description>${notes}</description>
      <pubDate>${new Date(Date.UTC(2026, 9, 1, 8)).toUTCString()}</pubDate>
      <enclosure url="https://media.example/${itemGuid}.mp3"
                 length="120000" type="audio/mpeg"/>
      <itunes:duration>120</itunes:duration>
    </item>
  </channel>
</rss>
`;

const hash = createHash('sha1').update(itemGuid).digest('hex').slice(0, 7);
const episodePath = `/show/${guid}/ep/${hash}?url=${encodeURIComponent(feedUrl)}`;

test('notes in plain text are read by their lines', async ({ page, context }) => {
  await context.route(url => url.pathname === '/proxy', route => {
    const url = new URL(route.request().url()).searchParams.get('url');
    if (url !== feedUrl) return route.fallback();
    return route.fulfill({ contentType: 'application/rss+xml', body: rss });
  });
  const shown = page.getByRole('main').getByRole('region', { name: 'Show notes' });
  const paragraphs = shown.locator('p');
  const style = (locator, property) =>
    locator.evaluate((el, name) => getComputedStyle(el)[name], property);

  await page.goto(episodePath);
  await expect(paragraphs).toHaveCount(3);
  await expect(paragraphs.nth(0), 'a long line is a paragraph').toHaveText(prose);
  await expect(paragraphs.nth(1).locator('br'), 'short lines in a row stay lines').toHaveCount(2);
  await expect(shown.getByRole('listitem')).toHaveText(['Who owns the view?', 'Is a bridge a road?']);
  await expect(shown.getByRole('separator')).toHaveCount(1);

  const link = shown.locator('a[href="https://example.org/more"]');
  await expect(link.locator('span').first(), 'a bare address is a link, without the full stop')
    .toHaveText('https://example.org/more');
  await expect(link).toHaveAttribute('target', '_blank');
  await expect(paragraphs.nth(2)).toContainText('More at https://example.org/more');

  // the run of lines stands apart from the prose and starts flush
  expect(await style(paragraphs.nth(1), 'textIndent')).toBe('0px');
  expect(parseFloat(await style(paragraphs.nth(1), 'marginTop'))).toBeGreaterThan(0);
});
