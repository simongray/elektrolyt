(ns dk.simongray.elektrolyt.library.sync
  "Syncing the listener's library with their other devices. The one way
  to sync so far is through the sync folder that the app's server keeps
  at /dav/, when it keeps one.

  Each browser is a device. A sync runs as the app starts, when the page
  is shown again and a few seconds after a change. Nothing syncs while an
  episode plays, since its position changes every few seconds, so the sync
  waits for the pause.

  The feeds don't sync. A show that another device subscribed to arrives
  without its feed, which the refresh after the sync fetches."
  (:require [dk.simongray.like-minded.store.webdav :as webdav]
            [dk.simongray.podcast.app.library :as library]
            [dk.simongray.elektrolyt.library :as app-library]
            [dk.simongray.elektrolyt.library.devices :as devices]
            [dk.simongray.elektrolyt.library.refresh :as refresh]
            [dk.simongray.elektrolyt.player :as player]
            [dk.simongray.elektrolyt.player.audio :as audio]
            [dk.simongray.elektrolyt.runtime :as runtime]
            [taoensso.telemere :as tel]))

(defonce ^{:doc "The promise of this tab's sync under way, or nil."}
  running
  (atom nil))

(defn backend
  "The backend of the `way` that this browser syncs, as devices/way has it."
  [{:keys [kind] :as way}]
  (library/backend (case kind
                     :server (webdav/store (str js/location.origin "/dav/")))))

(defn ready?
  "Whether the library in `state` can sync now: this browser has a way to
  sync, and nothing plays, in this tab or in another."
  [{:keys [library player] :as state}]
  (boolean (and library
                (devices/way state)
                (not (player/playing player (player/shown-id player))))))

(defn next-one
  "When the library in `state` should sync next, or nil while it can't."
  [{:keys [library] :as state}]
  (when (ready? state)
    (library/next-sync library)))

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
  "Merge `synced`, what a sync gave, into the library in `store`, and log a
  backend that failed. It returns how the sync went: :synced, :failed, or
  :busy for one that made way for another tab's sync, which changes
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

;; podcast-clj's guide, Sync the listeners of a website: the other devices
;; get only what the browser has stored, whose stamps are in order
;; https://github.com/simongray/podcast-clj/blob/master/doc/building-an-app.md#sync-the-listeners-of-a-website
(defn sync!
  "A promise of syncing the library in `store` with the listener's other
  devices, or of this tab's sync under way, which resolves to how it
  went, as finished! has it. It's nil while the library can't sync, which
  includes while an episode plays, unless the listener `asked?`."
  ([store]
   (sync! store false))
  ([store asked?]
   (let [state @store
         way   (devices/way state)]
     (when (if asked?
             (and (:library state) way)
             (ready? state))
       (or @running
           (reset! running
                   (-> (app-library/caught-up! store)
                       (.then #(app-library/save! store))
                       (.then #(library/sync! (:library @app-library/known) [(backend way)]))
                       (.then (fn [synced]
                                (let [outcome (finished! store synced)]
                                  (schedule! store)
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
  "Sync the library in `store` since the listener asked, also while an
  episode plays, and say how it goes in the status line of the Sync group
  in Settings."
  [store]
  (let [said #(swap! store assoc :settings-status {:group :sync :text (devices/status-text %)})]
    (said :syncing)
    (.then (js/Promise.resolve (sync! store true)) said)))

(defn sync-if-due!
  "Sync the library in `store` if it's due, or else wait until it is."
  [store]
  (if (due? @store)
    (sync! store)
    (schedule! store)))

(defn changed!
  "Sync the library in `store` if it's due, or else wait until it is, when
  the state went from `old` to `new` with another profile, or with another
  answer to whether it can sync, e.g. as an episode pauses."
  [store old new]
  (when-not (and (identical? (get-in old [:library :profile])
                             (get-in new [:library :profile]))
                 (= (ready? old) (ready? new)))
    (sync-if-due! store)))

(defn start!
  "Sync the library in `store` now, and from now on whenever the page is
  shown again and whenever a sync is due."
  [store]
  (runtime/watch! store ::changes (fn [old new] (changed! store old new)))
  (runtime/on-visible! #(sync! store))
  (sync! store))
