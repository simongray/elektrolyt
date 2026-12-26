// The ways that a browser can sync, besides the folder that the app's
// server keeps: documents that the listener carries by hand, a WebDAV
// folder that they name, and a folder on the computer that they pick.
// Each browser keeps its own way, also over a reload, with what the
// listener gave for the other kinds.

import { mkdtempSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test, expect, navLink, serve, showPath, showTitle, subscribed } from './fixtures.mjs';

/** The Sync group of Settings in the `page`. */
function syncGroup(page) {
  return page.getByRole('group', { name: 'Sync' });
}

/** Subscribe to the show in the `page`, and wait for the subscription's save. */
async function subscribe(page, origin = '') {
  await page.goto(origin + showPath);
  await page.getByRole('main').getByRole('button', { name: `Subscribe to ${showTitle}` }).click();
  await subscribed(page);
}

/** Save the document of the browser of the `page` into a new folder, and return the folder. */
async function saveDocument(page) {
  const folder = mkdtempSync(join(tmpdir(), 'elektrolyt-by-hand-'));
  const download = page.waitForEvent('download');
  await syncGroup(page).getByRole('button', { name: 'Save' }).click();
  const file = await download;
  await file.saveAs(join(folder, file.suggestedFilename()));
  await expect(syncGroup(page).getByRole('status')).toHaveText(/^Saved .+\.edn\.$/);
  return folder;
}

test('two devices sync by hand, with documents that the listener carries', async ({ page, browser, show }) => {
  // the first device subscribes and saves its document
  await subscribe(page);
  await page.goto('/settings');
  const group = syncGroup(page);
  await expect(group.getByLabel('Sync through')).toHaveValue('none');
  await group.getByLabel('Sync through').selectOption({ label: 'By hand' });
  const folder = await saveDocument(page);

  // the second loads the folder, and has the show
  const context = await browser.newContext();
  await serve(context, show);
  const other = await context.newPage();
  await other.goto('/settings');
  const there = syncGroup(other);
  await there.getByLabel('Sync through').selectOption({ label: 'By hand' });
  await there.getByLabel('Load the folder').setInputFiles(folder);
  await expect(there.getByRole('status')).toHaveText('Loaded the folder.');
  await there.getByLabel('Load the folder').setInputFiles(folder);
  await expect(there.getByRole('status')).toHaveText('The folder had nothing new.');
  await navLink(other, 'Library').click();
  await expect(other.getByRole('region', { name: 'Shows' }).getByRole('heading', { name: showTitle }))
    .toBeVisible();

  // and the first hears of the second from its document in turn
  await navLink(other, 'Settings').click();
  const back = await saveDocument(other);
  await group.getByLabel('Load the folder').setInputFiles(back);
  await expect(group.getByRole('status')).toHaveText('Loaded the folder.');
  await expect(group.getByRole('button', { name: /^Remove / })).toHaveCount(1);
  await context.close();
});

test('a browser syncs through a WebDAV folder that the listener names', async ({ page, browser, show, request }, testInfo) => {
  test.setTimeout(90_000);
  // the server that keeps a sync folder, whose folder is a WebDAV folder too
  const origin = `http://localhost:${JSON.parse(process.env.E2E_WAYS_PORTS)[testInfo.project.name]}`;
  const address = `${origin}/dav/`;
  await subscribe(page, origin);
  await page.goto(`${origin}/settings`);
  const group = syncGroup(page);
  // by way of the rows of another kind, whose file input mustn't turn into a field of this one
  await group.getByLabel('Sync through').selectOption({ label: 'By hand' });
  await expect(group.getByLabel('Load the folder')).toBeAttached();
  await group.getByLabel('Sync through').selectOption({ label: 'This server' });
  await group.getByLabel('Sync through').selectOption({ label: 'WebDAV' });
  // the browser syncs as before until the folder is given
  await expect(group.getByRole('button', { name: 'Sync now' })).toBeVisible();

  // an address that isn't one, and one where nothing answers
  await group.getByLabel('Address').fill('podcasts');
  await group.getByRole('button', { name: 'Connect' }).click();
  await expect(group.getByRole('status')).toHaveText("That isn't the address of a folder on a server.");
  await group.getByLabel('Address').fill('http://localhost:9/dav/');
  await group.getByRole('button', { name: 'Connect' }).click();
  await expect(group.getByRole('status')).toHaveText(/^Couldn't reach that address from this page\./);

  // the folder itself, which then holds this browser's document and the subscription list
  await group.getByLabel('Address').fill(address.slice(0, -1));
  await group.getByRole('button', { name: 'Connect' }).click();
  await expect(group.getByRole('status')).toHaveText('Synced.');
  await expect(group.getByLabel('Sync through')).toHaveValue('webdav');
  const listing = await (await request.fetch(address, { method: 'PROPFIND', headers: { Depth: '1' } })).text();
  expect(listing).toMatch(/[0-9a-f-]{36}\.edn/);
  expect(listing).toContain('subscriptions.opml');
  expect(listing).not.toContain('store-check-probe');

  // the browser keeps the way with its address over a reload, and syncs it again
  await page.reload();
  await expect(group.getByLabel('Sync through')).toHaveValue('webdav');
  await expect(group.getByLabel('Address')).toHaveValue(address);
  await group.getByRole('button', { name: 'Sync now' }).click();
  await expect(group.getByRole('status')).toHaveText('Synced.');

  // after a look at another kind, the folder is as it was, with nothing typed again
  await group.getByLabel('Sync through').selectOption({ label: 'By hand' });
  await expect(group.getByLabel('Address')).toHaveCount(0);
  await group.getByLabel('Sync through').selectOption({ label: 'WebDAV' });
  await expect(group.getByLabel('Address')).toHaveValue(address);
  await group.getByRole('button', { name: 'Connect' }).click();
  await expect(group.getByRole('status')).toHaveText('Synced.');

  // back at the server's own folder, it syncs there afresh
  await group.getByLabel('Sync through').selectOption({ label: 'This server' });
  await expect(group.getByLabel('Address')).toHaveCount(0);
  await group.getByRole('button', { name: 'Sync now' }).click();
  await expect(group.getByRole('status')).toHaveText('Synced.');
});

test('a browser syncs through a folder that the listener picks', async ({ page, browserName }) => {
  // only Chrome and Edge pick a folder, so the others don't offer one
  await page.addInitScript(() => {
    if (window.showDirectoryPicker) {
      // the picker itself needs a person, so the origin's private folder stands in for theirs
      window.showDirectoryPicker = async () =>
        (await navigator.storage.getDirectory()).getDirectoryHandle('Podcasts', { create: true });
    }
  });
  await subscribe(page);
  await page.goto('/settings');
  const group = syncGroup(page);
  const kinds = await group.getByLabel('Sync through').locator('option').allTextContents();
  expect(kinds.includes('A folder')).toBe(browserName === 'chromium');
  test.skip(browserName !== 'chromium', 'only Chrome and Edge pick a folder');

  await group.getByLabel('Sync through').selectOption({ label: 'A folder' });
  await expect(group.getByText('None chosen yet.')).toBeVisible();
  await group.getByRole('button', { name: 'Choose a folder' }).click();
  await expect(group.getByRole('status')).toHaveText('Synced.');
  await expect(group.getByText('Podcasts', { exact: true })).toBeVisible();
  const names = () => page.evaluate(async () => {
    const folder = await (await navigator.storage.getDirectory()).getDirectoryHandle('Podcasts');
    const found = [];
    for await (const name of folder.keys()) found.push(name);
    return found.sort();
  });
  expect(await names()).toEqual([expect.stringMatching(/^[0-9a-f-]{36}\.edn$/), 'subscriptions.opml']);

  // the browser keeps the folder over a reload, and syncs through it again
  await page.reload();
  await expect(group.getByLabel('Sync through')).toHaveValue('folder');
  await expect(group.getByText('Podcasts', { exact: true })).toBeVisible();
  await group.getByRole('button', { name: 'Sync now' }).click();
  await expect(group.getByRole('status')).toHaveText('Synced.');

  // after a look at another kind, the folder is still the one to sync through
  await group.getByLabel('Sync through').selectOption({ label: 'By hand' });
  await expect(group.getByRole('button', { name: 'Sync now' })).toHaveCount(0);
  await group.getByLabel('Sync through').selectOption({ label: 'A folder' });
  await expect(group.getByText('Podcasts', { exact: true })).toBeVisible();
  await group.getByRole('button', { name: 'Sync now' }).click();
  await expect(group.getByRole('status')).toHaveText('Synced.');
});
