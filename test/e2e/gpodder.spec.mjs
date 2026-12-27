// The server as a device of the listener: it serves the gpodder API over the
// sync folder, so that another podcast app gets what a browser synced.

import { test, expect, feedUrl, showPath, showTitle, subscribed, syncGroup } from './fixtures.mjs';

test('another podcast app gets the subscriptions from the server', async ({ page, request }, testInfo) => {
  const origin = `http://localhost:${JSON.parse(process.env.E2E_DEVICE_PORTS)[testInfo.project.name]}`;
  /** What the gpodder API answers the app of any user for `path`, as JSON. */
  const api = async path => {
    const answer = await request.get(`${origin}/api/2/${path}`, {
      headers: { Authorization: `Basic ${Buffer.from('anyone:anything').toString('base64')}` },
    });
    expect(answer.status()).toBe(200);
    return answer.json();
  };

  // the browser subscribes and syncs through the server's folder
  await page.goto(origin + showPath);
  await page.getByRole('main').getByRole('button', { name: `Subscribe to ${showTitle}` }).click();
  await subscribed(page);
  await page.goto(`${origin}/settings`);
  const group = syncGroup(page);
  await expect(group.getByText('Other podcast apps')).toBeVisible();
  await group.getByRole('button', { name: 'Sync now' }).click();
  await expect(group.getByRole('status')).toHaveText('Synced.');

  // an app that syncs with gpodder.net asks the server, and gets the show
  expect((await api('subscriptions/anyone/phone.json?since=0')).add).toContain(feedUrl);

  // and the server's device for such apps is among the browser's, which can't remove it
  await group.getByRole('button', { name: 'Sync now' }).click();
  await expect(group.getByText("Elektrolyt's server, for gpodder apps")).toBeVisible();
  await expect(group.getByRole('button', { name: /^Remove / })).toHaveCount(0);
});
