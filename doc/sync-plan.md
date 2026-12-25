# Sync: the next steps

*2026-12-25, for Simon Gray. A plan for what to build on the sync of
[7fbe62d](https://github.com/simongray/elektrolyt/commit/7fbe62d), which
runs on the Pi at http://elektrolyt.pi.*

Sync works, but you can't see it. A browser that's gone stays a device
forever, and a change can take 15 minutes to show in a tab that's left
open. This plan fixes those first and then extends sync, in stages that
each ship on their own. The order puts what you need to see and operate
sync before anything that builds on it, and leaves the two stages that
change what the server is for last.

| Stage | What you get | Size | Mostly in |
| --- | --- | --- | --- |
| 1. See it | A status and Sync now in Settings | S | The page |
| 2. Devices | Names, a list, and a way to retire one | M | The page, like-minded |
| 3. Positions that survive | A sync while playing and as the page is hidden | S | The page |
| 4. Changes within seconds | An open tab follows the others | M | The page, like-minded |
| 5. Playing elsewhere | "Playing on iPhone", and Play here | L | The page |
| 6. A subscription list | An OPML file beside the documents | S | The page |
| 7. Sealed documents | A passphrase, for a server that isn't yours | M | The page |
| 8. Several listeners | A sync folder each | M | The server |
| 9. The server as a device | Fresh feeds, and AntennaPod | L | The server, podcast-clj |


## Where it stands

Stage 1 is built. Two things differ from the plan below:

- **Sync has no status of its own in the store.** The group reads when
  this browser last synced from what the library already keeps for the
  next sync, which the tabs share. A sync that you ask for says how it
  goes in the status line that every group of Settings has. So nothing
  new is kept.
- **A failure is in the row's own words, without a notice.** The row says
  that this browser couldn't sync and when, and its Sync now is the way
  to try again, so a Try again beside it would be a second button for the
  same thing.


## How the code is laid out

The stages share a few decisions, so that each adds to the same places.

- **The model apart from the effects.** The effects stay in
  `library.sync`: the step, its timing and what it listens to. A new
  `library.devices` holds the pure functions that the views read, e.g.
  the devices and the words for a status, and `library.devices.ui` holds
  the views. That's how `library.saves` and `library.saves.ui` stand
  beside `library`.
- **One status in the store.** A sync writes `:sync-status`, the way a
  refresh writes `:refresh-status`: whether it runs, when the last one
  ended and what it reported. Everything that the page shows about sync
  comes from it and from the profile.
- **What a device says of itself goes in the profile.** Its name and
  platform sync with everything else, through mind-meld's registry.
  What belongs to this browser alone stays out, e.g. a passphrase.
- **The server stays a folder.** It keeps no state about devices and
  runs no sync of its own until stage 9, which is why that stage is last.
- **Generic pieces go to the libraries.** A stage names the function that
  like-minded or podcast-clj lacks. The coordination stays in the app.

Every stage ends with a unit test of its model, the two-device test in
`test/e2e/sync.spec.mjs` extended to cover it, and its rows in
[STATE.md](../STATE.md).


## Stage 1: see it

Settings gets a group, Sync, at `/settings#sync`: when this browser last
synced, a Sync now button, and one line when a sync failed, with Try
again. The line is a `ui.notices/line`, like the one for a failed save. A
sync that you ask for announces its start and its result to a screen
reader
([WCAG 2.2, 4.1.3](https://www.w3.org/WAI/WCAG22/Understanding/status-messages.html)),
and one that runs by itself announces nothing. The group is there only
when the server keeps a sync folder.

This is first because every later stage is easier to build and to trust
once the page shows what a sync did.


## Stage 2: devices

Each browser gets a name from its platform, e.g. "iPhone", until you give
it another. The Sync group lists your devices, marks those that lag, and
lets you retire one. It also has Stop syncing in this browser, which
leaves cleanly, so that the others stop waiting for it.

The libraries have nearly all of it: `identify`, `devices`, `lagging` and
`retire` in mind-meld, and `library/leave!` and `library/with-device` in
podcast-clj. A device that lags holds back the cleanup of deletions on
every other device, which is why
[podcast-clj's guide](https://github.com/simongray/podcast-clj/blob/master/doc/building-an-app.md#sync-the-listeners-of-a-website)
asks an app to offer this. Private windows and cleared site data leave
such devices behind.

One thing is missing. The profile has no last-synced time on purpose,
since it would rewrite every document at every sync
([Syncing, Devices](https://github.com/simongray/podcast-clj/blob/master/doc/sync.md#devices)).
Each document does carry the time it was written, which like-minded reads
and drops. Returning it with what a sync read would let the list say
"last seen 3 weeks ago", which is what tells a dead device from one that's
only behind.


## Stage 3: positions that survive

Today a position reaches the other devices at a pause. If the phone runs
out of battery, or iOS suspends the page, they never hear of it. Two
changes fix that:

- **A sync every few minutes while an episode plays.** The app times this
  itself, since `library/next-sync` asks for a sync seconds after every
  report of the position, which is too often.
- **A sync as the page is hidden,** the last moment that a page can count
  on ([Page Lifecycle](https://developer.chrome.com/docs/web-platform/page-lifecycle-api)).
  A request can outlive its page only with fetch's keepalive, which
  wary-fetch doesn't pass on yet. Until it does, this sync may be cut
  short, and the next start makes up for it.


## Stage 4: changes within seconds

A tab that's left open follows the other devices only every 15 minutes.
While its page is visible, it would instead ask the folder for its listing
every 15 seconds or so, and sync only when a document changed. A listing
is one small request, and the cursors that a sync keeps already say which
versions this device has read. The comparison belongs in like-minded,
which knows the cursors' shape.

The server could push instead, with server-sent events. Over plain HTTP
that costs each open tab one of the browser's six connections to the
server for as long as it's open
([MDN, EventSource](https://developer.mozilla.org/en-US/docs/Web/API/EventSource)),
the same limit that made Subscribe stall. So the listing comes first,
since it works everywhere, and a push can follow where the server is
behind HTTPS.


## Stage 5: playing elsewhere

The player says "Playing on iPhone" while another device plays, and Play
here takes over where it is. Tabs of one browser already do this, through
`player/elsewhere` and the player's channel, so this stage widens that
from tabs to devices rather than adding a second mechanism.

What a device plays, and where it is, changes every few seconds, so it
can't go in the profile, whose whole document would be written each time.
Each device writes a small document of its own beside it instead, with a
name that a sync of the profiles passes over. The other devices read it
with the listing of stage 4, which is why this stage needs stages 3
and 4.

Taking over pauses the other device once it reads the new document, up to
15 seconds later. That delay is the reason to look at a push again here.


## Stage 6: a subscription list

With `:opml? true`, `library/backend` writes `subscriptions.opml` beside
the documents, for any podcast app to import, and as a backup that needs
no Elektrolyt to read. It's one option and a test, and it depends on
nothing above, so it can go in whenever you like.


## Stage 7: sealed documents

A passphrase in the Sync group seals each document with like-minded's
[encrypted store](https://github.com/simongray/like-minded/blob/master/src/dk/simongray/like_minded/store/encrypted.cljc),
so that the server holds ciphertext. On your own Pi it buys little. It
matters once the folder is on a server that isn't yours.

The passphrase stays in this browser and never syncs, so each device asks
for it once. A device without it can't read the others, and a lost one
can't be recovered. Sealed documents also rule out stage 9, since a
server can't be a device of documents that it can't read.


## Stage 8: several listeners

The server gives each listener a folder, chosen by who sent the request,
and the page keeps a library per account. The folder is small: the WebDAV
handler is made for each request over that listener's store. The login is
the real work, and
[the public server proposal](public-server-proposal.md) covers it. On a
tailnet, Tailscale Serve names the person in a header, which would do for
a household without any login code.


## Stage 9: the server as a device

The server would sync as a device of yours and keep your feeds fresh. A
new browser would then start with its feeds ready, and the server could
serve [the gpodder API](https://gpoddernet.readthedocs.io/en/latest/api/index.html),
so that AntennaPod and similar apps share your subscriptions and progress.
That API names an episode by the URL of its file, which only a server
that fetched the feeds can resolve. So the two come together or not at
all.

It's last because it changes a principle: the server would hold your
profile in the clear and do work of its own, where today it does only
what a browser can't. podcast-clj's own server does all of this already,
but its device is in `server/`, outside the library, so it would move
into the library first.


## Decisions for you

- **The Sync group.** Is Settings the place, as a group of its own, and
  should the list of devices live there too?
- **Names.** Should a browser name itself from its platform, or stay
  nameless until you name it?
- **One playback.** In stage 5, should Play here pause the other device,
  like it pauses another tab, or may two devices play at once?
- **Stage 4.** Is a listing every 15 seconds fine, or would you rather put
  the Pi behind HTTPS and have the server push?
- **Stage 9.** Do you want it at all? Without it, AntennaPod stays out,
  and stage 7 stays possible.
- **Order.** Stages 6, 7 and 8 depend on nothing between them and can
  move. I'd build 1 to 4 in order.
