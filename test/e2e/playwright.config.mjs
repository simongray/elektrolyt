// The end-to-end tests, in Firefox, WebKit and your installed Chrome,
// against the app's own server on a free port. The server serves the app
// that the watch built into public/, or with E2E_RELEASE=1, the release
// that user/release! built into target/release/.
//
//     npm run e2e

import { mkdtempSync } from 'node:fs';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { defineConfig } from '@playwright/test';

/** A promise of a port on localhost that nothing listens on. */
function freePort() {
  return new Promise((resolve, reject) => {
    const server = createServer().once('error', reject);
    server.listen(0, 'localhost', () => {
      const { port } = server.address();
      server.close(() => resolve(port));
    });
  });
}

// Each worker loads this file again, so the runner picks the port once and
// the workers inherit it with the rest of its environment.
process.env.E2E_PORT ||= String(await freePort());

const port = process.env.E2E_PORT;

// The server above keeps no sync folder, so that the devices of two tests
// never sync with each other. sync.spec.mjs opens a server that does, one
// for each browser, since they run the test at once. So do ways.spec.mjs
// and seal.spec.mjs, whose devices would else meet those of another spec.
// The servers of listeners.spec.mjs tell their listeners apart by a header,
// and those of gpodder.spec.mjs are devices of the listener themselves.
/** A free port for each browser, as JSON. */
async function portsOfBrowsers() {
  return JSON.stringify({ firefox: await freePort(), chrome: await freePort(), webkit: await freePort() });
}
process.env.E2E_SYNC_PORTS ||= await portsOfBrowsers();
process.env.E2E_WAYS_PORTS ||= await portsOfBrowsers();
process.env.E2E_SEAL_PORTS ||= await portsOfBrowsers();
process.env.E2E_LISTENER_PORTS ||= await portsOfBrowsers();
process.env.E2E_DEVICE_PORTS ||= await portsOfBrowsers();
process.env.E2E_SYNC_DIR ||= mkdtempSync(join(tmpdir(), 'elektrolyt-sync-'));

// without the secrets of the Podcast Index, which no test searches
const release = process.env.E2E_RELEASE
  ? ' :client-dir \\"target/release\\" :release? true'
  : '';
/**
 * The Clojure form that starts a server with a sync folder on each of the
 * `ports`, a map as JSON, with more settings from `settings`, a function of
 * the server's sync folder.
 */
function syncServers(ports, settings = () => '') {
  return Object.values(JSON.parse(ports)).map(syncPort => {
    const folder = `${process.env.E2E_SYNC_DIR}/${syncPort}`;
    return ' (io.pedestal.connector/start! (dk.simongray.elektrolyt.server/connector'
      + ` {:port ${syncPort}${release || ' :client-dir \\"public\\"'}`
      + ` :sync-dir \\"${folder}\\"${settings(folder)}}))`;
  }).join('');
}
const syncing = syncServers(process.env.E2E_SYNC_PORTS)
  + syncServers(process.env.E2E_WAYS_PORTS)
  + syncServers(process.env.E2E_SEAL_PORTS)
  + syncServers(process.env.E2E_LISTENER_PORTS, () => ' :listener-header \\"x-listener\\"')
  // no timer steps these devices, and the gpodder API syncs at each call
  + syncServers(process.env.E2E_DEVICE_PORTS, folder =>
    ` :devices (dk.simongray.elektrolyt.server.device/registry \\"${folder}\\" \\"${folder}-device\\")`);
const start = '((requiring-resolve \'dk.simongray.elektrolyt.server/start!)'
  + ` {:port ${port} :secrets nil${release}})${syncing}`;

// the libraries from the checkouts beside this one, like the watch's,
// unless E2E_ALIASES names other aliases, e.g. ':server' on GitHub
const aliases = process.env.E2E_ALIASES ?? ':server:local';

export default defineConfig({
  testMatch: '*.spec.mjs',
  outputDir: '../../target/e2e',
  // In CI, a test that fails runs once more, so that a flake in its timing
  // doesn't fail the run. Playwright still counts it as flaky, and the github
  // reporter shows the error of its failed attempt on the run's page.
  retries: process.env.CI ? 1 : 0,
  reporter: process.env.CI ? [['list'], ['github']] : 'list',
  fullyParallel: true,
  use: {
    baseURL: `http://localhost:${port}`,
    trace: 'retain-on-failure',
    // so that a test measures what's still, and a test of a motion asks for
    // no-preference itself; motion_test checks that the CSS gates each
    reducedMotion: 'reduce',
  },
  projects: [
    { name: 'firefox', use: { browserName: 'firefox' } },
    { name: 'chrome', use: { browserName: 'chromium', channel: 'chrome' } },
    { name: 'webkit', use: { browserName: 'webkit' } },
  ],
  webServer: {
    command: `clojure -M${aliases} -e "${start}"`,
    cwd: fileURLToPath(new URL('../..', import.meta.url)),
    url: `http://localhost:${port}/api/server`,
    timeout: 120_000,
  },
});
