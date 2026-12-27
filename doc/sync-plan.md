# Sync: the next steps

*2026-12-25, for Simon Gray. A plan for what to build on the sync of
[7fbe62d](https://github.com/simongray/elektrolyt/commit/7fbe62d), which
runs on the Pi at http://elektrolyt.pi.*

Sync works, but you can't see it. A browser that's gone stays a device
forever, and a change can take 15 minutes to show in a tab that's left
open. This plan fixes those first and then extends sync, in stages that
each ship on their own. The order puts what you need to see and operate
sync before anything that builds on it. The two stages that change what
the server is for come late, and a second way to sync is last only until
you want one.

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
| 10. Another way to sync | A folder or a server that you already have, in place of this server's | M | The page |


## Where it stands

All ten stages are built, so the server's folder is one of several
[ways to sync](#ways-to-sync) that a browser can choose. These things
differ from the plan below:

- **The Sync group is always there,** with a menu of the ways to sync.
  The server's folder is the option "This server", which is offered only
  where the server has one.
- **Sync has no status of its own in the store.** The group reads when
  this browser last synced from what the library already keeps for the
  next sync, which the tabs share. A sync that you ask for says how it
  goes in the status line that every group of Settings has. So nothing
  new is kept.
- **A failure is in the row's own words, without a notice.** The row says
  that this browser couldn't sync and when, and its Sync now is the way
  to try again, so a Try again beside it would be a second button for the
  same thing.
- **When a device was last active comes from the profile.** A device
  stamps what it says of itself each time it merges news, and this browser
  notes the latest change that it merged from each of the others. So
  like-minded needed no change.
- **A browser's name has its browser in it,** e.g. "Firefox on Mac", since
  two browsers on one machine would otherwise share a name. Retiring a
  device is called Remove in the group.
- **The group doesn't mark a device that lags.** Between its syncs a
  device only reads, and it says what it has read at its next sync, so
  the others would call it behind most of the time. When it was last
  active tells a dead device from a live one.
- **The devices are rows of the group, not a list of their own.** With a
  list between two sets of rows, Chrome drew none of the first set once
  the list grew, until something else laid the page out.
- **While an episode plays, the syncs are five minutes apart.** Each one
  writes the device's whole document, which has about 250 bytes for each
  episode with a position, e.g. 90 kB for 300 of them. Coming back to the
  page and Sync now still sync at once. The wait is podcast-clj's rather
  than the app's: the app tells `library/next-sync` that an episode
  plays, and a `:sync-cadence` in the library's config would set another
  wait.
- **A page that's hidden syncs only when something changed since its last
  sync,** e.g. a pause that the sync hadn't caught up with, or the
  position of an episode that plays.
- **No request outlives its page.** A keepalive request carries 64 KiB at
  most
  ([MDN](https://developer.mozilla.org/en-US/docs/Web/API/RequestInit#keepalive)),
  and the document passes that at 200 to 250 episodes with a position. So
  closing a tab within seconds of a change still leaves that change to
  the next start. The small document of [stage 5](#stage-5-playing-elsewhere)
  would fit, but it's written without keepalive so far: a device that
  goes mid-play counts as gone 45 seconds after it last wrote.
- **Between its syncs, a visible page only reads.** Had it synced whenever
  the listing showed a changed document, two open devices would write in
  turn: one change took three writes before both were quiet, and while an
  episode plays they'd never be. So every 15 seconds the page pulls, which
  is one listing when nothing is new, and what it read goes out with its
  next sync. The wait is like-minded's, whose `pull!` and `next-pull`
  podcast-clj's library has too.
- **One playback at a time.** A device that begins to play pauses the one
  that played, like a tab does, whatever the episode. Of two that play,
  the one that began last plays on, which is play-nice's rule for tabs
  and devices alike. It works between two tabs over plain HTTP too,
  where no Web Lock pauses the first.
- **The player names the other device in a badge,** before the show,
  with the device's name alone. A screen reader still hears "Playing on"
  before it.
- **Only Play here reaches another device.** While one plays, the seek
  bar, the skips and the speed of the others only show what they are
  there, since a command would arrive up to 15 seconds late.
- **A page that plays pulls while it's hidden,** every 15 seconds, and
  writes where it is with each pull. That's how a phone in a pocket hears
  that another device took over, and how the others know that it still
  plays: after three missed writes it counts as gone.
- **An episode that begins to play syncs at once.** While it plays, a
  change would otherwise wait five minutes, and another device can't show
  an episode that it doesn't know.
- **No push.** At a hand-off both devices play for up to 15 seconds. A
  push would make the server more than a folder, so it waits until the
  hand-off has been used as it is.
- **Every device writes the subscription list,** once each time its
  subscriptions change, with the same bytes as the others. A position
  that moves on doesn't rewrite it. Podcast apps import such a list from
  a file rather than an address, so Export in Settings stays the way to
  hand one to an app, and the folder's copy is the backup.
- **A browser chooses its way under Sync in Settings:** this server, a
  folder, WebDAV, or by hand. A folder has to be picked and a WebDAV
  server has to pass a trial write, and the browser syncs as before until
  then. What you entered for one kind is kept when you switch to another.
- **By hand is a kind of its own,** with Save and a folder to load, rather
  than the fallback of the folder kind. A browser that can't open a
  folder doesn't offer one.
- **A WebDAV folder is reached from the page alone.** The other server has
  to let the page in through CORS, and the app's server forwards nothing,
  which the plan called the larger part. Settings says so when the trial
  fails.
- **What a device plays travels only through a server.** A sync client
  carries a file in its own time and keeps every version of it, so a
  device writes no playing document to a folder.
- **The way is kept in IndexedDB,** in a database of its own, since a
  folder's handle can't go in localStorage. The password is there in the
  clear, like everything that a page keeps. It's only ever sent to the
  server that you entered it for.
- **A passphrase seals any way,** the server's folder and files by hand
  included, not only a folder that isn't yours. A browser tries it on a
  sealed document of another device before it keeps it, and Settings says
  when a device lacks the passphrase or has another one.
- **A sealed folder has no subscription list,** since the list would give
  away what the passphrase hides. Sealing removes the one that's there,
  and a tab that was hidden reads the passphrase before its next sync.
- **A browser that can't open the sealed documents only reads.** Each
  sync reads before it writes, which costs one more listing. Had such a
  browser written, its profile and the subscription list would lie in
  the clear beside the sealed ones, e.g. from a page over plain HTTP,
  which can't seal. A pull reports a sealed document only when it's
  new, so the browser notes what it found in localStorage, where a
  reload and its other tabs find it.
- **Unseal writes once all the same,** or the devices could never be
  unsealed: each would wait for the others' documents. After that write
  the browser only reads until the others are unsealed too. The sealed
  document of a device that was removed doesn't count, since only a
  device that writes deletes it.
- **A document that the passphrase doesn't open is skipped,** where
  like-minded's sealing store fails the whole pull over it. Otherwise
  such a document of a removed device would stop every sync, the one
  that deletes it included.
- **A saved way that can't be read isn't taken for none.** A tab keeps
  the way that it has, and a page that starts without one doesn't sync
  until it reads the way or the listener chooses one. Otherwise a
  browser with a passphrase would sync through the server's folder in
  the clear whenever IndexedDB failed.
- **Sealing only hides.** Whoever keeps the folder can still delete a
  document, put an older one back or add a plain one. Binding each
  document to its name, and refusing plain ones where a passphrase is
  set, would be changes to like-minded's sealed store.
- **Listeners are told apart by a header alone,** which a proxy in front
  sets, e.g. Tailscale Serve. The server has no login of its own, and
  [the public server proposal](public-server-proposal.md) stays a
  proposal. Anyone who reaches the port can send the header, so with one
  the server starts only on localhost, or where `ELEKTROLYT_PROXY_ONLY`
  says that nothing but the proxy reaches it. Without one it doesn't
  start over a sync folder that holds the listeners' folders.
- **Each listener's folder has an address of its own,** which the page
  gets from the server. A page that still holds one listener's library is
  refused at another's folder, e.g. a tab left open while someone else
  logged in at the proxy.
- **A browser keeps a library for each listener,** by the address of
  their folder. The first one takes over the library that was there, and
  the page loads again when the server answers with another folder. A
  browser that can't store which library is in use doesn't sync through
  the server. A page that was open when someone else logged in keeps its
  library until it's loaded again, and can't sync meanwhile.
- **The server is a device only when asked,** with
  `ELEKTROLYT_DEVICE=true`, since it then reads your profile. It serves
  the gpodder API without a login of its own, like the sync folder.
- **A sealed folder has no server device.** Where the server finds a
  sealed document, it deletes its own two documents and what it saved,
  and refuses the gpodder API until the documents are plain again.
- **The server's devices can't be removed in Settings,** since a removed
  device can't come back under its id, and the server has no Settings to
  join again from. They can while the server is no device, e.g. over
  sealed documents, so a device that finds itself removed takes an id
  of a next generation, kept in its data folder.
- **A step of the server's device fetches two feeds at most,** of 20 MB
  at most. Under the image's heap of 320 MB, a step over 64 MB of feeds
  passed and one over 128 MB ran out of memory (measured on 2026-12-27).
- **A new browser still fetches its own feeds.** The server's device
  keeps only the slim part of each feed, which names the episodes for the
  gpodder API, and hands no feeds to the page.
- **podcast-clj's device moved into the library,** as `app.device`,
  without its timer and its log, which each server brings.
- **Sealing needs HTTPS or localhost,** where a browser has its
  encryption. Over plain HTTP, as on the Pi's own name, Settings doesn't
  offer it.


## Ways to sync

The folder that the app's server keeps is one way to sync. A folder of
Dropbox, or a Nextcloud that you already have, would be others. So the
stages below keep three things apart, of which only the last differs
from one way to another:

- **Your devices** are in the profile: their names, the list, and
  retiring one. They're the same however the documents travel.
- **A sync** is one step: read the other devices' documents, merge, and
  write this device's. Sync now, the waits between syncs and "never
  while an episode plays" belong to the step.
- **A way** is where the documents go: a kind of store and its settings.
  Each browser keeps its own, since an address, a password or a picked
  folder belongs to that browser alone.

A browser syncs one way at a time, so that nothing has to keep two ways
in step. Joplin and AntennaPod do the same, with one target or provider
that you choose
([Joplin](https://joplinapp.org/help/apps/sync/),
[AntennaPod](https://antennapod.org/documentation/general/synchronization)).
Changing the way takes no export, since each device holds the whole
library: it writes its document to the new place, and the devices find
each other again once they've all changed.

The libraries already cover these ways, and
[stage 10](#stage-10-another-way-to-sync) says what each one lacks:

| Way | What you give it | In the libraries |
| --- | --- | --- |
| This server's folder | Nothing | like-minded's WebDAV store. Built. |
| A WebDAV folder elsewhere, e.g. Nextcloud or Fastmail | An address and an app password | The same store |
| A folder that a sync client mirrors, e.g. Dropbox or Syncthing | The folder, picked once | like-minded's folder store |
| Files by hand | A file to save and a folder to load, each time | `library/document`, and the folder store over a file input |


## How the code is laid out

The stages share a few decisions, so that each adds to the same places.

- **A way is data.** The server says only that it keeps a folder, as
  `:sync-folder?`, and `library.ways` keeps what the listener chose in
  this browser. From the two, `devices/way` returns a map of the kind and
  what the kind needs. `library.sync` makes the backend for that map, and
  the Sync group shows its rows. A new kind is added in those places.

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
which knows the cursors' shape. A way without a cheap listing, e.g.
files by hand, keeps the 15 minutes.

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
no Elektrolyt to read. It's one option of a way and a test, and it
depends on nothing above, so it can go in whenever you like.


## Stage 7: sealed documents

A passphrase on a way seals its documents with like-minded's
[encrypted store](https://github.com/simongray/like-minded/blob/master/src/dk/simongray/like_minded/store/encrypted.cljc),
so that whoever keeps them holds ciphertext. On your own Pi it buys
little. It matters for a way that isn't yours, e.g. a folder of Dropbox,
so it belongs with stage 10.

The passphrase stays in this browser and never syncs, so each device asks
for it once. A device without it can't read the others, and a lost one
can't be recovered. Sealing the server's own folder also rules out
stage 9, since a server can't be a device of documents that it can't
read.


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

A browser could reach AntennaPod without this stage, through a gpodder
server such as gpodder.net, which podcast-clj has a backend for. A
gpodder server keeps subscriptions and play progress only, so it can't be
the way that your browsers sync. It would run beside the way, which is
the one case of two at once.


## Stage 10: another way to sync

A way from [the table above](#ways-to-sync) that a browser can sync in
place of the server's folder. The first one also brings what every later
one reuses:

- **The way that this browser keeps,** beside the library and never in
  the profile, with a choice of kind in the Sync group. Where the server
  keeps a folder, that's the way until you choose another.
- **Changing the way** starts the sync afresh in the new place. The
  devices still on the old way stop hearing from this one until they
  change too, so the choice says so first.

What each way lacks beyond that:

- **A WebDAV folder elsewhere** needs a place in this browser for its
  password. Where the other server refuses a page from another origin,
  the app's server would also have to forward the requests, which is the
  larger part
  ([Unique features, 14](unique-features-2026.md#14-sync-through-a-folder-or-server-you-already-have)).
- **A folder that a sync client mirrors** can be picked in Chrome and
  Edge alone
  ([Providers](https://github.com/simongray/like-minded/blob/master/doc/providers.md#folders-in-a-browser-as-of-october-2026)).
  Firefox and Safari, the iPhone's included, sync through it by hand.
- **Files by hand** are two buttons rather than a way that a sync runs
  through by itself: Save this device's document, and Load the folder.

You'd use none of the three today. The case that you can see coming is
a mobile app that syncs through iCloud, with the
website syncing through the same folder. With iCloud Drive that's the
second of the three, since the app's folder there is a folder on a Mac
too. CloudKit, iCloud's database, isn't a folder, so it would need a
store of its own in like-minded.


## Decisions for you

- **Stage 9.** Do you want it at all? Without it, AntennaPod stays out,
  and stage 7 stays possible.
- **Order.** Stages 6, 7 and 8 depend on nothing between them and can
  move, and stage 10 needs only stages 1 and 2. I'd build 1 to 4 in
  order.
