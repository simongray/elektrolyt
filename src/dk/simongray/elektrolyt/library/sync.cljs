(ns dk.simongray.elektrolyt.library.sync
  "Syncing the listener's library with their other devices through the
  sync folder that the app's server keeps at /dav/, when it keeps one.

  Each browser is a device. It writes its whole profile to the folder as
  one document, and reads the documents of the other devices. A sync runs
  as the app starts, when the page is shown again and a few seconds after
  a change. Nothing syncs while an episode plays, since its position
  changes every few seconds, so the sync waits for the pause.

  The feeds don't sync. A show that another device subscribed to arrives
  without its feed, which the refresh after the sync fetches."
  (:require [dk.simongray.like-minded.store.webdav :as webdav]
            [dk.simongray.podcast.app.library :as library]
            [dk.simongray.elektrolyt.library :as app-library]
            [dk.simongray.elektrolyt.library.refresh :as refresh]
            [dk.simongray.elektrolyt.player :as player]
            [dk.simongray.elektrolyt.player.audio :as audio]
            [dk.simongray.elektrolyt.runtime :as runtime]
            [taoensso.telemere :as tel]))

(defonce ^{:doc "The promise of this tab's sync under way, or nil."}
  running
  (atom nil))

(defn backends
  "The backends of a sync: the sync folder at /dav/ on the page's origin."
  []
  [(library/backend (webdav/store (str js/location.origin "/dav/")))])

(defn ready?
  "Whether the library in `state` can sync now: the server keeps a sync
  folder, and nothing plays, in this tab or in another."
  [{:keys [library server player] :as state}]
  (boolean (and library
                (:sync? server)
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
  backend that failed. After a failure the next sync comes later, by
  like-minded's waits. A sync that made way for another tab's sync changes
  nothing, so that this tab tries again."
  [store {:keys [library report] :as synced}]
  (let [found (set (map :id report))]
    (when (found :sync/backend-failed)
      (tel/log! {:level :warn :id :library/sync-failed :data {:report report}}
                "The library didn't sync"))
    (when-not (found :sync/overlapping-step)
      (merged! store library))))

;; podcast-clj's guide, Sync the listeners of a website: the other devices
;; get only what the browser has stored, whose stamps are in order
;; https://github.com/simongray/podcast-clj/blob/master/doc/building-an-app.md#sync-the-listeners-of-a-website
(defn sync!
  "A promise of syncing the library in `store` with the listener's other
  devices, or of this tab's sync under way, or nil while it can't sync.

  The sync starts from the library that the browser has stored, once this
  tab has read what the other tabs wrote and written its own changes. What
  it gives is merged into the library as one more change. A refresh
  follows, which fetches the feeds of the shows that came with it."
  [store]
  (when (ready? @store)
    (or @running
        (reset! running
                (-> (app-library/caught-up! store)
                    (.catch (constantly nil))
                    (.then #(app-library/save! store))
                    (.then #(library/sync! (:library @app-library/known) (backends)))
                    (.then (fn [synced]
                             (finished! store synced)
                             (schedule! store)
                             (refresh/refresh-if-due! store)))
                    ;; the library counts no failure for an exception, so
                    ;; the next try waits five minutes rather than start
                    ;; at once
                    (.catch (fn [e]
                              (tel/log! {:level :error :id :library/sync-failed :error e}
                                        "The library didn't sync")
                              (runtime/later! ::next 300000 #(sync-if-due! store))))
                    (.finally #(reset! running nil)))))))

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
