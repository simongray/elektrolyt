// Sealed documents: a passphrase in one browser seals what it writes to the
// sync folder, and another browser reads that only once it has the same
// passphrase. The server keeps a sync folder for this spec alone.

import { mkdtempSync, readFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test, expect, navLink, serve, showPath, showTitle, subscribed, syncGroup } from './fixtures.mjs';

const passphrase = 'correct horse battery staple';

test('a passphrase seals the documents, and another device reads them once it has it', async ({ page, browser, show, request }, testInfo) => {
  test.setTimeout(120_000);
  const origin = `http://localhost:${JSON.parse(process.env.E2E_SEAL_PORTS)[testInfo.project.name]}`;
  const address = `${origin}/dav/`;
  /** The names of the devices' documents and of the subscription list in the folder. */
  const documents = async () => {
    const listing = await (await request.fetch(address, { method: 'PROPFIND', headers: { Depth: '1' } })).text();
    return [...new Set(listing.match(/[0-9a-f-]{36}\.edn|subscriptions\.opml/g) ?? [])];
  };
  /** The body of the document `name` in the folder. */
  const body = async name => (await request.get(address + name)).text();

  // the first device subscribes and syncs, which leaves its document and the list of its shows
  await page.goto(origin + showPath);
  await page.getByRole('main').getByRole('button', { name: `Subscribe to ${showTitle}` }).click();
  await subscribed(page);
  await page.goto(`${origin}/settings`);
  const group = syncGroup(page);
  await group.getByRole('button', { name: 'Sync now' }).click();
  await expect(group.getByRole('status')).toHaveText('Synced.');
  expect(await documents()).toContain('subscriptions.opml');

  // sealed, the folder holds an envelope and no list of the shows
  await group.getByRole('button', { name: 'Seal' }).click();
  await expect(group.getByRole('status')).toHaveText('Enter a passphrase first.');
  await group.getByLabel('Passphrase').fill(passphrase);
  await group.getByRole('button', { name: 'Seal' }).click();
  await expect(group.getByRole('button', { name: 'Unseal' })).toBeVisible();
  await expect(group.getByRole('status')).toHaveText('Synced.');
  await expect.poll(documents).toEqual([expect.stringMatching(/\.edn$/)]);
  const [first] = await documents();
  expect(await body(first)).toMatch(/^\{:encrypted 1/);

  // a second device can't read it, says so, and writes nothing beside it in the clear
  const context = await browser.newContext();
  await serve(context, show);
  const other = await context.newPage();
  await other.goto(`${origin}/settings`);
  const there = syncGroup(other);
  await there.getByRole('button', { name: 'Sync now' }).click();
  await expect(there.getByRole('status'))
    .toHaveText("This browser wrote nothing, since your other devices' documents are sealed.");
  await expect(there.getByText("Your other devices' documents are sealed. Enter their passphrase to sync with them."))
    .toBeVisible();
  await expect(there.getByRole('button', { name: /^Remove / })).toHaveCount(0);
  expect(await documents()).toEqual([first]);

  // a passphrase that's too short, and one that doesn't open the documents, are refused
  await there.getByLabel('Passphrase').fill('short');
  await there.getByRole('button', { name: 'Seal' }).click();
  await expect(there.getByRole('status')).toHaveText('A passphrase needs at least 8 characters.');
  await there.getByLabel('Passphrase').fill('not the passphrase');
  await there.getByRole('button', { name: 'Seal' }).click();
  await expect(there.getByRole('status')).toHaveText("That passphrase doesn't open your other devices' documents.");
  await expect(there.getByRole('button', { name: 'Unseal' })).toHaveCount(0);

  // with the right one, it has the first device and its show
  await there.getByLabel('Passphrase').fill(passphrase);
  await there.getByRole('button', { name: 'Seal' }).click();
  await expect(there.getByRole('button', { name: 'Unseal' })).toBeVisible();
  await expect(there.getByRole('status')).toHaveText('Synced.');
  await expect(there.getByRole('button', { name: /^Remove / })).toHaveCount(1);
  await navLink(other, 'Library').click();
  await expect(other.getByRole('region', { name: 'Shows' }).getByRole('heading', { name: showTitle }))
    .toBeVisible();

  // the first reads the second's sealed document in turn, and both are envelopes
  await group.getByRole('button', { name: 'Sync now' }).click();
  await expect(group.getByRole('button', { name: /^Remove / })).toHaveCount(1);
  const sealed = await documents();
  expect(sealed).toHaveLength(2);
  for (const name of sealed) expect(await body(name)).toMatch(/^\{:encrypted 1/);

  // the browser keeps the passphrase over a reload
  await page.reload();
  await expect(group.getByRole('button', { name: 'Unseal' })).toBeVisible();

  // unsealed, the first device writes its document in the clear once, and then only reads
  await group.getByRole('button', { name: 'Unseal' }).click();
  await expect(group.getByLabel('Passphrase')).toBeVisible();
  await expect.poll(() => body(first)).not.toMatch(/^\{:encrypted/);
  const hint = group.getByText("Your other devices' documents are sealed. Enter their passphrase to sync with them.");
  await expect(hint).toBeVisible();

  // once the second is unsealed too, both documents are in the clear and they sync as before
  await other.goto(`${origin}/settings`);
  await there.getByRole('button', { name: 'Unseal' }).click();
  await expect(there.getByRole('status')).toHaveText('Synced.');
  for (const name of sealed) expect(await body(name)).not.toMatch(/^\{:encrypted/);
  await group.getByRole('button', { name: 'Sync now' }).click();
  await expect(group.getByRole('status')).toHaveText('Synced.');
  await expect(hint).toHaveCount(0);

  // the second seals again, and the first writes nothing of a change, also after a reload
  await there.getByLabel('Passphrase').fill(passphrase);
  await there.getByRole('button', { name: 'Seal' }).click();
  await expect(there.getByRole('status')).toHaveText('Synced.');
  const second = sealed.find(name => name !== first);
  const lost = await body(second);
  expect(lost).toMatch(/^\{:encrypted 1/);
  const refused = "This browser wrote nothing, since your other devices' documents are sealed.";
  await group.getByRole('button', { name: 'Sync now' }).click();
  await expect(group.getByRole('status')).toHaveText(refused);
  const plain = await body(first);
  await group.getByLabel('This browser').fill('Study');
  await group.getByLabel('This browser').blur();
  await page.reload();
  await group.getByRole('button', { name: 'Sync now' }).click();
  await expect(group.getByRole('status')).toHaveText(refused);
  expect(await body(first)).toBe(plain);

  // once the first has removed the second, that device's document no longer counts
  await context.close();
  await group.getByRole('button', { name: /^Remove / }).click();
  await expect.poll(documents, { timeout: 30_000 }).not.toContain(second);
  expect(await body(first)).toContain('Study');

  // a document that a new passphrase doesn't open is skipped, e.g. one that a sync client
  // put back for the removed device, and the sync deletes it again
  await request.put(address + second, { data: lost });
  await group.getByLabel('Passphrase').fill('another passphrase');
  await group.getByRole('button', { name: 'Seal' }).click();
  await expect(group.getByRole('status')).toHaveText('Synced.');
  await expect.poll(documents).not.toContain(second);
  expect(await body(first)).toMatch(/^\{:encrypted 1/);
});

test('a page that syncs by hand seals the document that it saves', async ({ page, browser, show }) => {
  await page.goto(showPath);
  await page.getByRole('main').getByRole('button', { name: `Subscribe to ${showTitle}` }).click();
  await subscribed(page);
  await page.goto('/settings');
  const group = syncGroup(page);
  await group.getByLabel('Sync through').selectOption({ label: 'By hand' });
  await group.getByLabel('Passphrase').fill(passphrase);
  await group.getByRole('button', { name: 'Seal' }).click();
  await expect(group.getByRole('status')).toHaveText('The documents that you save are sealed from now on.');
  const download = page.waitForEvent('download');
  await group.getByRole('button', { name: 'Save' }).click();
  const file = await download;
  const folder = mkdtempSync(join(tmpdir(), 'elektrolyt-sealed-'));
  await file.saveAs(join(folder, file.suggestedFilename()));
  expect(readFileSync(join(folder, file.suggestedFilename()), 'utf8')).toMatch(/^\{:encrypted 1/);

  // another browser loads the folder: not without the passphrase, then with it
  const context = await browser.newContext();
  await serve(context, show);
  const other = await context.newPage();
  await other.goto('/settings');
  const there = syncGroup(other);
  await there.getByLabel('Sync through').selectOption({ label: 'By hand' });
  await there.getByLabel('Load the folder').setInputFiles(folder);
  await expect(there.getByRole('status')).toHaveText("A document in the folder couldn't be read.");
  await there.getByLabel('Passphrase').fill(passphrase);
  await there.getByRole('button', { name: 'Seal' }).click();
  await expect(there.getByRole('status')).toHaveText('The documents that you save are sealed from now on.');
  await there.getByLabel('Load the folder').setInputFiles(folder);
  await expect(there.getByRole('status')).toHaveText('Loaded the folder.');
  await navLink(other, 'Library').click();
  await expect(other.getByRole('region', { name: 'Shows' }).getByRole('heading', { name: showTitle }))
    .toBeVisible();
  await context.close();
});
