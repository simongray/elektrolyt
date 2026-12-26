(ns dk.simongray.elektrolyt.library.sync
  "Syncing the listener's library with their other devices. The one way
  to sync so far is through the sync folder that the app's server keeps
  at /dav/, when it keeps one.

  Each browser is a device. A sync runs as the app starts, when the page
  is shown again, a few seconds after a change, and as the page is hidden
  with a change that hasn't synced. While an episode plays, its position
  changes every few seconds, so the syncs are minutes apart. Between the
  syncs, a page that's visible pulls every few seconds: it reads what the
  other devices wrote and writes nothing.

  What a device plays, and where it is, changes too often for its
  profile. It writes that to a small document of its own beside the
  profiles, which the others read with each pull, so that their players
  show it and can take it over. A page that plays keeps pulling while
  it's hidden, which is how it hears that another device took over.

  The feeds don't sync. A show that another device subscribed to arrives
  without its feed, which the refresh after the sync fetches."
  (:require [clojure.string :as str]
            [dk.simongray.like-minded.device :as device]
            [dk.simongray.like-minded.store.webdav :as webdav]
            [dk.simongray.podcast.app.library :as library]
            [dk.simongray.elektrolyt.library :as app-library]
            [dk.simongray.elektrolyt.library.devices :as devices]
            [dk.simongray.elektrolyt.library.refresh :as refresh]
            [dk.simongray.elektrolyt.player :as player]
            [dk.simongray.elektrolyt.player.audio :as audio]
            [dk.simongray.elektrolyt.runtime :as runtime]
            [dk.simongray.elektrolyt.runtime.local :as local]
            [taoensso.telemere :as tel]))

(defonce ^{:doc "The promise of this tab's sync under way, or nil."}
  running
  (atom nil))

(defonce ^{:doc "The promise of this tab's pull under way, or nil."}
  pulling
  (atom nil))

(defonce ^{:doc "The documents that this tab's last sync or pull listed in
  the store of its way, or nil."}
  listed
  (atom nil))

(defonce ^{:doc "The versions of the other devices' playing documents that
  this tab has read, by name."}
  heard
  (atom {}))

(defonce ^{:doc "The promise of this tab's last write of its device's
  playing document, so that the writes land in order."}
  telling
  (atom (js/Promise.resolve nil)))

;; A sync and a pull each list the store, and the listing names the
;; playing documents too, so the store notes it rather than list again
(defn document-store
  "The document store of the `way` that this browser syncs, as devices/way
  has it, which notes each listing that it makes."
  [{:keys [kind] :as way}]
  (-> (case kind
        :server (webdav/store (str js/location.origin "/dav/")))
      (update :list (fn [list]
                      #(.then (js/Promise.resolve (list))
                              (fn [documents] (reset! listed documents)))))))

;; The listener's subscriptions lie beside the profiles as an OPML
;; subscription list too, which any podcast app can import from a file,
;; and which needs no Elektrolyt to read. A device writes it only when its
;; subscriptions change, with the same bytes as the others (measured on
;; 2026-12-26), so a position that moves on never rewrites it.
;; https://opml.org/spec2.opml#subscriptionLists
;; https://support.pocketcasts.com/article/opml-import/
(defn backend
  "The backend of the `way` that this browser syncs, as devices/way has
  it, which keeps subscriptions.opml beside the profiles."
  [way]
  (library/backend (document-store way) {:opml? true}))

(defn ready?
  "Whether the library in `state` can sync: it's read, and this browser
  syncs."
  [{:keys [library] :as state}]
  (boolean (and library (devices/syncs? state))))

(defn playing?
  "Whether an episode plays in `state`, in this tab or in another."
  [{:keys [player] :as state}]
  (some? (player/playing player (player/shown-id player))))

(defn next-one
  "When the library in `state` should sync next, or nil while it can't.
  While an episode plays, a change waits minutes, the :playing of
  podcast-clj's default-sync-cadence."
  [{:keys [library] :as state}]
  (when (ready? state)
    (library/next-sync library {:playing? (playing? state)})))

(defn due?
  "Whether the library in `state` is due to sync now."
  [state]
  (when-let [next-one (next-one state)]
    (<= (inst-ms next-one) (js/Date.now))))

(declare sync-if-due!)

(defn schedule!
  "Sync the library in `store` when it's next due, e.g. a few seconds after
  a change."
  [store]
  (runtime/cancel! ::next)
  (when-let [next-one (next-one @store)]
    (runtime/later! ::next
                    (max 1000 (- (inst-ms next-one) (js/Date.now)))
                    #(sync-if-due! store))))

(defn merged!
  "Merge the `synced` library that a sync gave into the library in `store`,
  and save it. When the listener played on another device meanwhile, the
  paused player takes up the episode where they left it."
  [store synced]
  (let [before (audio/left-off @store)]
    (app-library/change! store {:operation [:library/synced synced]})
    (when (not= before (audio/left-off @store))
      (audio/pick-up! store))
    (app-library/save! store)))

(defn finished!
  "Merge `synced`, what a sync or a pull gave, into the library in `store`,
  and log a backend that failed. It returns how it went: :synced, :failed,
  or :busy for one that made way for another tab's sync, which changes
  nothing, so that this tab tries again. After a failure the next sync
  comes later, by like-minded's waits."
  [store {:keys [library report] :as synced}]
  (let [found   (set (map :id report))
        failed? (found :sync/backend-failed)]
    (when failed?
      (tel/log! {:level :warn :id :library/sync-failed :data {:report report}}
                "The library didn't sync"))
    (if (found :sync/overlapping-step)
      :busy
      (do (merged! store library)
          (if failed? :failed :synced)))))

(defn named!
  "Give this browser a name among the devices of the library in `store`,
  from its user agent, unless it has one."
  [store]
  (when-not (devices/own-name @store)
    (app-library/change! store {:operation [:devices/describe
                                            {:name (devices/default-name js/navigator.userAgent)}]})))

(defn tell-devices!
  "Write what this tab's player plays in `store` to its device's playing
  document, for the listener's other devices to read, after any write
  under way."
  [store]
  (let [{:keys [library] :as state} @store]
    (when-let [told (and (ready? state) (audio/telling store))]
      (let [put  (:put (document-store (devices/way state)))
            name (player/document-name (get-in library [:profile :device]))
            body (player/document told (:pull library/default-sync-cadence))]
        (swap! telling
               (fn [written]
                 (-> written
                     (.then #(put name body {}))
                     (.catch #(tel/log! {:level :warn :id :player/tell-failed :error %}
                                        "The other devices weren't told what plays")))))))))

(defn hear-devices!
  "Read the playing documents of the listener's other devices that the
  last listing shows as changed since this tab read them, and take each
  into the player in `store`."
  [store]
  (let [{:keys [library] :as state} @store
        fetch (:fetch (document-store (devices/way state)))
        own   (player/document-name (get-in library [:profile :device]))]
    (doseq [{:keys [name version]} @listed
            :when (and (str/ends-with? name player/document-extension)
                       (not= own name)
                       (not= version (get @heard name)))]
      (-> (js/Promise.resolve (fetch name {}))
          (.then (fn [{:keys [body]}]
                   (swap! heard assoc name version)
                   (some->> (player/from-document name body) (audio/told! store))))
          (.catch #(tel/log! {:level :warn :id :player/hear-failed :data {:name name} :error %}
                             "What another device plays wasn't read"))))))

(defn played-elsewhere!
  "Read what the listener's other devices play into the player in `store`
  as a sync or a pull ends, and tell them where this tab's element is
  while it plays, which is how they know that it still does."
  [store]
  (when (ready? @store)
    (hear-devices! store)
    (when (audio/playing-element)
      (tell-devices! store))))

(defn forget-playing!
  "Delete the playing document of the `device` from the way that the
  library in `store` syncs, e.g. as the device is removed."
  [store device]
  (when-let [way (devices/way @store)]
    (-> (js/Promise.resolve ((:delete (document-store way)) (player/document-name device)))
        (.catch (constantly nil)))))

;; A hidden page that plays would never hear that another device took the
;; playback over, e.g. a phone in a pocket. Chrome doesn't slow the timers
;; of a hidden page that made sound in the past 30 seconds.
;; https://developer.chrome.com/blog/timer-throttling-in-chrome-88
(defn pulls?
  "Whether this page pulls between its syncs: while it's visible, and
  while its element plays."
  []
  (boolean (or (runtime/visible?) (audio/playing-element))))

(declare pull!)

(defn schedule-pull!
  "Set the timer for the next pull into the library in `store`, a few
  seconds from now, as a sync or a pull ends. It sets none while the page
  doesn't pull or the library can't sync, nor after a sync or a pull that
  failed, which the next sync tries again."
  [store]
  (runtime/cancel! ::pull)
  (let [{:keys [library] :as state} @store
        now (js/Date.)]
    (when-let [next-one (and (pulls?)
                             (ready? state)
                             (library/next-pull library {:pulled now}))]
      (runtime/later! ::pull (- (inst-ms next-one) (inst-ms now)) #(pull! store)))))

;; Two devices that each sync when the other wrote would write in turn:
;; one change took three writes before both were quiet (measured on
;; 2026-12-26), and while an episode plays, they'd never be. So a page
;; only reads between its syncs, which with nothing new is one listing of
;; the folder, and what it read goes out with its next sync.
(defn pull!
  "A promise of pulling what the listener's other devices wrote into the
  library in `store`, without writing, and of pulling again later. It's
  nil while the page doesn't pull, the library can't sync, or a sync or a
  pull is under way, since a sync pulls too."
  [store]
  (let [{given :library :as state} @store]
    (when (and (ready? state) (pulls?) (not @running) (not @pulling))
      (reset! pulling
              (-> (library/pull! given [(backend (devices/way state))])
                  (.then (fn [{:keys [library] :as pulled}]
                           ;; a pull that brought nothing leaves nothing to
                           ;; merge or save
                           (when (not= library given)
                             (finished! store pulled)
                             (schedule! store)
                             (refresh/refresh-if-due! store))
                           (played-elsewhere! store)
                           (schedule-pull! store)))
                  (.catch (fn [e]
                            (tel/log! {:level :error :id :library/pull-failed :error e}
                                      "The library didn't pull")))
                  (.finally #(reset! pulling nil)))))))

;; podcast-clj's guide, Sync the listeners of a website: the other devices
;; get only what the browser has stored, whose stamps are in order
;; https://github.com/simongray/podcast-clj/blob/master/doc/building-an-app.md#sync-the-listeners-of-a-website
(defn sync!
  "A promise of syncing the library in `store` with the listener's other
  devices, or of this tab's sync under way, which resolves to how it
  went, as finished! has it. It's nil while the library can't sync. A
  pull under way ends first, since one step of a device runs at a time."
  [store]
  (let [state @store]
    (when (ready? state)
      (or @running
          (do (named! store)
              (reset! running
                      (-> (js/Promise.resolve @pulling)
                          (.then #(app-library/caught-up! store))
                          (.then #(app-library/save! store))
                          (.then #(library/sync! (:library @app-library/known)
                                                 [(backend (devices/way state))]))
                          (.then (fn [synced]
                                   (let [outcome (finished! store synced)]
                                     (schedule! store)
                                     (played-elsewhere! store)
                                     (schedule-pull! store)
                                     (refresh/refresh-if-due! store)
                                     outcome)))
                          (.catch (fn [e]
                                    (tel/log! {:level :error :id :library/sync-failed :error e}
                                              "The library didn't sync")
                                    :failed))
                          (.finally #(reset! running nil)))))))))

;; WCAG 2.2, SC 4.1.3 Status Messages. A sync that runs by itself says
;; nothing.
;; https://www.w3.org/WAI/WCAG22/Understanding/status-messages.html
(defn asked!
  "Sync the library in `store` since the listener asked, and say how it
  goes in the status line of the Sync group in Settings."
  [store]
  (let [said #(swap! store assoc :settings-status {:group :sync :text (devices/status-text %)})]
    (said :syncing)
    (.then (js/Promise.resolve (sync! store)) said)))

(defn leave!
  "Stop syncing the library in `store` in this browser, at the listener's
  word, and say how it goes in the status line of the Sync group. Its
  device is retired through the way that it syncs, so that the other
  devices stop waiting for it, and the library stays as it is."
  [store]
  (let [state @store
        said  #(swap! store assoc :settings-status {:group :sync :text %})]
    (when (ready? state)
      (said "Stopping…")
      (-> (js/Promise.all #js [@running @pulling])
          (.then #(app-library/caught-up! store))
          (.then #(app-library/save! store))
          (.then #(library/leave! (:library @app-library/known) [(backend (devices/way state))]))
          (.then (fn [{:keys [library report]}]
                   (when (some (comp #{:sync/backend-failed} :id) report)
                     (throw (ex-info "The other devices weren't told" {:report report})))
                   (merged! store library)
                   (forget-playing! store (get-in library [:profile :device]))))
          (.then #(said "This browser no longer syncs."))
          (.catch (fn [e]
                    (tel/log! {:level :error :id :library/leave-failed :error e}
                              "The browser didn't leave the sync")
                    (said "Couldn't stop syncing.")))))))

(defn join!
  "Sync the library in `store` in this browser again, at the listener's
  word, as a new device with the name of the one that left, since a
  retired device can't come back."
  [store]
  (let [state @store
        id    (device/random-id)
        name  (devices/own-name state)]
    (when (and (:library state) (devices/way state) (devices/left? state))
      ;; the id that a library made anew would take, were this one lost
      (local/store! app-library/device-key id)
      (app-library/change! store {:operation [:devices/join id (if name {:name name} {})]})
      (asked! store))))

(defn sync-if-due!
  "Sync the library in `store` if it's due, or else wait until it is."
  [store]
  (if (due? @store)
    (sync! store)
    (schedule! store)))

;; Page Lifecycle API: hidden is the last state that a page can count on,
;; e.g. before a phone suspends it, so a change doesn't wait there for its
;; sync to be due. Only a request with fetch's keepalive outlives its
;; page, and it carries 64 KiB at most, less than the document of a
;; library in use. So a page that goes at once takes the sync with it,
;; and the next start makes up for it.
;; https://developer.chrome.com/docs/web-platform/page-lifecycle-api
;; https://developer.mozilla.org/en-US/docs/Web/API/RequestInit#keepalive
;;
;; An episode that begins to play is at the front of the queue, and may be
;; new to the library. While it plays, that change would wait minutes for
;; its sync, and another device can't show an episode that it doesn't
;; know.
(defn sync-changes!
  "Sync the library in `store` once this tab's sync under way has ended,
  if the profile changed since the last sync: as the page is hidden, and
  as an episode begins to play."
  [store]
  (.then (js/Promise.resolve @running)
         #(when (library/unsynced? (:library @store))
            (sync! store))))

(defn changed!
  "Sync the library in `store` if it's due, or else wait until it is, when
  the state went from `old` to `new` with another profile, or with another
  answer to whether it can sync or to whether an episode plays, e.g. as it
  pauses. As this tab's element begins to play an episode, sync what
  changed with it at once, and pull from then on. Tell the other devices
  of the playback where player/told-anew? says so."
  [store old new]
  (when (player/told-anew? (:player old) (:player new))
    (tell-devices! store))
  (when (player/began? (:player old) (:player new))
    (sync-changes! store)
    (schedule-pull! store))
  (when-not (and (identical? (get-in old [:library :profile])
                             (get-in new [:library :profile]))
                 (= (ready? old) (ready? new))
                 (= (playing? old) (playing? new)))
    (sync-if-due! store)))

(defn start!
  "Sync the library in `store` now, and from now on whenever the page is
  shown again, whenever it's hidden with a change that hasn't synced,
  whenever an episode begins to play, and whenever a sync is due. Each
  sync starts the pulls that follow it."
  [store]
  (runtime/watch! store ::changes (fn [old new] (changed! store old new)))
  (runtime/on-visible! #(sync! store))
  (runtime/on-hidden! #(sync-changes! store))
  (sync! store))
