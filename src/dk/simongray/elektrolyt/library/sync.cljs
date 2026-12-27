(ns dk.simongray.elektrolyt.library.sync
  "Syncing the listener's library with their other devices. A browser
  syncs through the sync folder that the app's server serves at /dav/, if
  the server has one, or through what the listener chose in Settings (see
  library.ways).

  Each browser is a device. It syncs when the app starts, when the page
  becomes visible again, a few seconds after a change, and when the page
  is hidden with a change still unsynced. During playback the position
  changes every few seconds, so syncs are then minutes apart. Between
  syncs, a visible page pulls every few seconds: it reads what the other
  devices wrote and writes nothing.

  What a device is playing changes too often to go in its profile. The
  device writes it to a small document of its own next to the profiles.
  The other devices read that document with each pull, so their players
  can show the episode and take it over. A page that's playing keeps
  pulling while it's hidden, so it notices when another device takes over.

  Feeds aren't synced. A show that another device subscribed to arrives
  without its feed, and the refresh after the sync fetches it."
  (:require [clojure.string :as str]
            [dk.simongray.like-minded.device :as device]
            [dk.simongray.like-minded.store.encrypted :as encrypted]
            [dk.simongray.like-minded.store.folder :as folder]
            [dk.simongray.like-minded.store.webdav :as webdav]
            [dk.simongray.mind-meld :as crdt]
            [dk.simongray.podcast.app.library :as library]
            [dk.simongray.elektrolyt.library :as app-library]
            [dk.simongray.elektrolyt.library.devices :as devices]
            [dk.simongray.elektrolyt.library.refresh :as refresh]
            [dk.simongray.elektrolyt.library.scope :as scope]
            [dk.simongray.elektrolyt.player :as player]
            [dk.simongray.elektrolyt.player.audio :as audio]
            [dk.simongray.elektrolyt.runtime :as runtime]
            [dk.simongray.elektrolyt.runtime.local :as local]
            [taoensso.telemere :as tel]))

(defonce ^{:doc "The promise of the sync that this tab is running, or nil."}
  running
  (atom nil))

(defonce ^{:doc "The promise of the pull that this tab is running, or nil."}
  pulling
  (atom nil))

(defonce ^{:doc "The documents in the sync store, from the listing that
  this tab's last sync or pull made, or nil."}
  listed
  (atom nil))

(defonce ^{:doc "The version of each playing document that this tab has
  read from another device, by the document's name."}
  heard
  (atom {}))

(defonce ^{:doc "The promise of this tab's last write to its device's
  playing document. Each write waits for it, so the writes land in order."}
  telling
  (atom (js/Promise.resolve nil)))

(defonce ^{:doc "The document store that this tab made last, as a map of
  the :way that it's for and the :store, or nil."}
  made
  (atom nil))

(defonce ^{:doc "The promise of this tab reading again how the browser
  syncs, e.g. when the page is shown, or nil. A sync waits for it."}
  settling
  (atom nil))

(defonce ^{:doc "Whether the listener has just stopped sealing in this
  tab. The next sync then writes without reading first (see step!)."}
  unsealed
  (atom false))

;; A pull fetches a document only when it has changed, so it reports a
;; sealed one once. The cursor that remembers the document is saved with
;; the library, which the tabs share and a reload keeps. So what the
;; browser found is kept as long as the cursor: "check" from when a pull
;; couldn't read a document until the browser has looked closer, and then
;; "needed" or "wrong".
(def seal-key
  "The localStorage key under which this browser notes that it met
  documents that it can't open where it syncs."
  (scope/scoped "dk.simongray.elektrolyt.seal"))

(defn plain-store
  "The document store for `way`, a map from devices/way. It reads and
  writes the documents as they are, sealed or not."
  [{:keys [kind path url username password handle] :as way}]
  (case kind
    :server (webdav/store (str js/location.origin (or path "/dav/")))
    :webdav (webdav/store url (if username
                                {:credentials {:username username :password password}}
                                {}))
    :folder (folder/store handle)))

;; Every sync and pull lists the store, and the listing includes the
;; playing documents. The store saves each listing, so that reading the
;; playing documents takes no second one.
;;
;; The encrypting store derives a key with PBKDF2 for each salt in the
;; documents, over 600,000 iterations, and caches it. A store made anew for
;; each write would derive its key every time, e.g. every few seconds
;; while an episode plays, so the store is kept until the way changes.
;; https://github.com/simongray/like-minded/blob/master/doc/reference.md#the-encrypted-envelope
;;
;; The sealing store rejects a document that its passphrase doesn't open,
;; and one such document fails a whole pull. So it's fetched again as it
;; is, and the sync skips it as a document that it can't read. Otherwise
;; a removed device's document that was sealed with an older passphrase
;; would stop every sync, the one that deletes it included.
(defn document-store
  "The document store for `way`, a map from devices/way. It saves each
  listing that it makes in listed. If the way has a :passphrase, the
  store seals the documents that it writes and opens those that it reads,
  and returns one that the passphrase doesn't open as it is. The same
  store is returned until the way changes."
  [{:keys [passphrase] :as way}]
  (let [plain   (plain-store way)
        sealing (when passphrase
                  (encrypted/store plain passphrase))
        fetch   (fn [name opts]
                  (-> (js/Promise.resolve nil)
                      (.then #((:fetch sealing) name opts))
                      (.catch #((:fetch plain) name {}))))
        make    #(-> (if sealing
                       (assoc sealing :fetch fetch)
                       plain)
                     (update :list (fn [list]
                                     (fn []
                                       (.then (js/Promise.resolve (list))
                                              (fn [documents]
                                                (reset! listed documents)))))))]
    (:store (swap! made #(if (= way (:way %))
                           %
                           {:way way :store (make)})))))

;; The sync folder also holds the subscriptions as an OPML file, which any
;; podcast app can import and which can be read without Elektrolyt. A
;; device writes the file only when its subscriptions change. Every device
;; writes the same bytes for the same subscriptions (measured on
;; 2026-12-26), so a change of position never rewrites it.
;; https://opml.org/spec2.opml#subscriptionLists
;; https://support.pocketcasts.com/article/opml-import/
;;
;; A listener who seals the documents hides what they listen to from
;; whoever keeps the folder, and the list of shows gives most of that
;; away. A sealed list would be no use to another app, so none is written.
;;
;; Each backend's sync cursor is saved under the backend's name, which
;; defaults to the store's name. A WebDAV store is named after its host,
;; and the app's own server can be that host too, so a WebDAV backend is
;; named after its whole address instead. So is the folder that the
;; server keeps for one of several listeners.
(defn backend
  "The sync backend for `way`, a map from devices/way. It also keeps
  subscriptions.opml next to the profiles, unless the way seals its
  documents."
  [{:keys [kind path url passphrase] :as way}]
  (library/backend (document-store way)
                   (cond-> {:opml? (nil? passphrase)}
                     (= :webdav kind) (assoc :name (str "WebDAV " url))
                     path             (assoc :name (str js/location.host path)))))

;; The encrypting store checks a passphrase only when it opens a document,
;; and a sync reports a sealed document that it can't open in words meant
;; for a developer. So the first sealed document of another device is
;; fetched as it is and tried with the passphrase.
(defn seal-of
  "Check `passphrase` against the first sealed document among `names` in
  the store for `way`, a map from devices/way. Returns a promise of
  :needed if one is sealed and `passphrase` is nil, of :wrong if
  `passphrase` doesn't open it, and of nil if it does or no document is
  sealed."
  [way passphrase names]
  (let [{:keys [fetch]} (plain-store way)
        sealed (fn sealed [[name & more]]
                 (if name
                   (.then (js/Promise.resolve (fetch name {}))
                          (fn [{:keys [body]}]
                            (if (encrypted/envelope body)
                              body
                              (sealed more))))
                   (js/Promise.resolve nil)))]
    (.then (sealed names)
           (fn [body]
             (cond
               (nil? body)       nil
               (nil? passphrase) :needed
               :else             (.then (encrypted/decrypt body passphrase)
                                        (constantly nil)
                                        (constantly :wrong)))))))

;; A removed device's document stays in the folder until a device writes
;; again. A sealed one, e.g. a lost phone's, would otherwise keep a
;; browser that only reads from ever writing.
(defn other-documents
  "The names of the sync documents of the listener's other devices among
  the listed `documents`, given the `profile` of this device. The
  documents of devices that the profile has as removed are left out."
  [documents profile]
  (let [extension ".edn"
        device    #(subs % 0 (- (count %) (count extension)))]
    (->> (map :name documents)
         (filter #(str/ends-with? % extension))
         (remove #(or (= (:device profile) (device %))
                      (crdt/retired? profile (device %)))))))

(defn ready?
  "Whether the library in `state` can sync: it has loaded, and the browser
  syncs without the listener's help (see devices/syncs?)."
  [{:keys [library] :as state}]
  (boolean (and library (devices/syncs? state))))

(defn playing?
  "Whether an episode is playing in `state`, in this tab or another one."
  [{:keys [player] :as state}]
  (some? (player/playing player (player/shown-id player))))

(defn next-one
  "The time of the next sync of the library in `state`, or nil if it can't
  sync. During playback a change waits a few minutes, which is the
  :playing interval of podcast-clj's default-sync-cadence.

  No sync is due while the browser can't open the sealed documents of the
  other devices, since it would write nothing (see step!). It still
  pulls, and a pull checks the seal again."
  [{:keys [library seal] :as state}]
  (when (and (ready? state) (nil? seal))
    (library/next-sync library {:playing? (playing? state)})))

(defn due?
  "Whether the library in `state` is due to sync now."
  [state]
  (when-let [next-one (next-one state)]
    (<= (inst-ms next-one) (js/Date.now))))

(declare sync-if-due!)

(defn schedule!
  "Set the timer that syncs the library in `store` when its next sync is
  due, e.g. a few seconds after a change."
  [store]
  (runtime/cancel! ::next)
  (when-let [next-one (next-one @store)]
    (runtime/later! ::next
                    (max 1000 (- (inst-ms next-one) (js/Date.now)))
                    #(sync-if-due! store))))

(defn merged!
  "Merge `synced`, the library that a sync returned, into the library in
  `store`, and save it. If the listener has played on another device
  since, the paused player moves to that episode and position."
  [store synced]
  (let [before (audio/left-off @store)]
    (app-library/change! store {:operation [:library/synced synced]})
    (when (not= before (audio/left-off @store))
      (audio/pick-up! store))
    (app-library/save! store)))

(defn check-seal!
  "Set the :seal of `store` to what seal-of returns for the documents that
  the last listing found, so that Settings can ask for a passphrase that's
  missing or wrong, and note it under seal-key. Returns a promise of the
  seal, or of :unknown if the documents can't be fetched, in which case
  the :seal and the note stay as they were."
  [store]
  (let [{:keys [library] :as state}  @store
        {:keys [passphrase] :as way} (devices/way state)]
    (if (devices/runs? way)
      (-> (seal-of way passphrase (other-documents @listed (:profile library)))
          (.then (fn [seal]
                   (if seal
                     (local/store! seal-key (name seal))
                     (local/forget! seal-key))
                   (when (not= seal (:seal @store))
                     (swap! store assoc :seal seal))
                   seal))
          (.catch (constantly :unknown)))
      (js/Promise.resolve :unknown))))

(defn finished!
  "Merge `synced`, the result of a sync or a pull, into the library in
  `store`, and log a backend that failed. Returns the outcome: :synced,
  :failed, or :busy when another tab was syncing. A busy step changes
  nothing, so this tab tries again. After a failure, like-minded's backoff
  delays the next sync.

  The seal is checked again when the step failed or skipped a document
  that it couldn't read, and while the last check found a problem. A
  document that couldn't be read is noted under seal-key first, since
  the library is saved with a cursor that doesn't fetch it again."
  [store {:keys [library report] :as synced}]
  (let [found   (set (map :id report))
        failed? (found :sync/backend-failed)]
    (when failed?
      (tel/log! {:level :warn :id :library/sync-failed :data {:report report}}
                "The library didn't sync"))
    (when (and (found :sync/unreadable-document)
               (nil? (local/stored seal-key)))
      (local/store! seal-key "check"))
    (when (or failed? (found :sync/unreadable-document) (:seal @store))
      (check-seal! store))
    (if (found :sync/overlapping-step)
      :busy
      (do (merged! store library)
          (if failed? :failed :synced)))))

;; Sealing hides what the listener's devices write from whoever keeps the
;; folder. A browser that can't open the sealed documents would undo that
;; by writing its own profile and the subscription list beside them in the
;; clear, e.g. on a page over plain HTTP, which can't seal. So each sync
;; reads first, and such a browser writes nothing.
;;
;; If that held for a browser that stops sealing, the listener's devices
;; could never be unsealed: each one would wait for the others' documents.
;; So the sync that follows Unseal writes once without reading, which is
;; the listener's own choice.
;;
;; A tab that has just loaded, or another tab, learns of the seal from
;; the browser's note under seal-key.
(defn step!
  "Sync the stored library of `store` through `backend`, and return a
  promise of the result, in the shape that library/sync! returns. The
  browser only pulls, and the result has :sealed? true, when it can't
  open the sealed documents of the listener's other devices. The promise
  rejects if it couldn't look for them."
  [store backend]
  (let [library (:library @app-library/known)]
    (if (first (reset-vals! unsealed false))
      (library/sync! library [backend])
      (.then (library/pull! library [backend])
             (fn [{pulled :library :keys [report] :as result}]
               (let [found (set (map :id report))]
                 (if (found :sync/backend-failed)
                   result
                   (.then (if (or (:seal @store)
                                  (local/stored seal-key)
                                  (found :sync/unreadable-document))
                            (check-seal! store)
                            (js/Promise.resolve nil))
                          #(case %
                             nil      (library/sync! pulled [backend])
                             :unknown (throw (ex-info "The other devices' documents couldn't be checked for a seal" {}))
                             (assoc result :sealed? true))))))))))

(defn named!
  "Name this browser among the devices of the library in `store`, unless
  it has a name already. The default name comes from the user agent."
  [store]
  (when-not (devices/own-name @store)
    (app-library/change! store {:operation [:devices/describe
                                            {:name (devices/default-name js/navigator.userAgent)}]})))

(defn live?
  "Whether the library in `state` can sync and its devices see each
  other's writes within seconds (see devices/live?). Only then does a
  device write what it's playing."
  [state]
  (and (ready? state) (devices/live? (devices/way state))))

(defn tell-devices!
  "Write what the player in `store` is playing to this device's playing
  document, where the listener's other devices read it. The write waits
  for the one before it."
  [store]
  (let [{:keys [library seal] :as state} @store]
    ;; nothing is written beside sealed documents that the browser can't
    ;; open, which a tab that has just loaded knows from the note
    (when-let [told (and (live? state)
                         (nil? seal)
                         (nil? (local/stored seal-key))
                         (audio/telling store))]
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
  "Fetch each playing document of another device that has changed since
  this tab last read it, going by the last listing, and pass what it
  holds to the player in `store`."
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
  "Update the player in `store` with what the listener's other devices are
  playing, when a sync or a pull ends. While this tab's audio element
  plays, also write its position, which is how the other devices can tell
  that it's still playing."
  [store]
  (when (live? @store)
    (hear-devices! store)
    (when (audio/playing-element)
      (tell-devices! store))))

(defn forget-playing!
  "Delete the playing document of `device` from the sync store of the
  library in `store`, e.g. when the device is removed."
  [store device]
  (let [way (devices/way @store)]
    (when (devices/live? way)
      (-> (js/Promise.resolve ((:delete (document-store way)) (player/document-name device)))
          (.catch (constantly nil))))))

;; A hidden page that's playing, e.g. on a phone in a pocket, has to keep
;; pulling, or it would never notice that another device took over. Chrome
;; doesn't throttle the timers of a hidden page that played sound within
;; the past 30 seconds.
;; https://developer.chrome.com/blog/timer-throttling-in-chrome-88
(defn pulls?
  "Whether this page pulls between syncs, which it does while it's visible
  or its audio element is playing."
  []
  (boolean (or (runtime/visible?) (audio/playing-element))))

;; The browser's permission for a picked folder can lapse between visits.
;; A sync that fails for that reason reports it only as a message, so the
;; permission is queried again.
;; https://github.com/simongray/like-minded/blob/master/doc/providers.md#folders-in-a-browser-as-of-october-2026
(defn check-permission!
  "Query the browser's permission for the folder that the library in
  `store` syncs through, if it syncs through one, so that Settings can
  offer to renew a lapsed permission."
  [store]
  (when-let [handle (:handle (devices/way @store))]
    (.then (folder/query-permission! handle)
           #(swap! store assoc-in [:way :permission] %))))

(declare pull!)

(defn schedule-pull!
  "Set the timer for the next pull into the library in `store`, a few
  seconds from now, when a sync or a pull ends. No timer is set while the
  page doesn't pull or the library can't sync. None is set after a failed
  sync or pull either, since the next sync retries."
  [store]
  (runtime/cancel! ::pull)
  (let [{:keys [library] :as state} @store
        now (js/Date.)]
    (when-let [next-one (and (pulls?)
                             (ready? state)
                             (library/next-pull library {:pulled now}))]
      (runtime/later! ::pull (- (inst-ms next-one) (inst-ms now)) #(pull! store)))))

;; If each device synced whenever another one wrote, two devices would
;; keep answering each other: one change took three writes to settle
;; (measured on 2026-12-26), and during playback they'd never settle. So
;; between syncs a page only reads, which costs one listing of the folder
;; when nothing is new. What it read goes out with its next sync.
(defn pull!
  "Pull what the listener's other devices wrote into the library in
  `store`, without writing anything, and schedule the next pull. Returns
  a promise, or nil if the page doesn't pull, the library can't sync, or
  a sync or a pull is already running, since a sync pulls too."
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

;; Only the stored library is synced, since its timestamps are in order.
;; See Sync the listeners of a website in podcast-clj's guide.
;; https://github.com/simongray/podcast-clj/blob/master/doc/building-an-app.md#sync-the-listeners-of-a-website
;;
;; Another tab may have changed how the browser syncs while this one was
;; hidden, e.g. sealed the documents. A sync through the old way would
;; then write what the listener just hid. So a sync waits until the tab
;; has read the way again, and takes the way from the store only then.
(defn sync!
  "Sync the library in `store` with the listener's other devices. Returns
  a promise of the outcome, which is the running sync's promise if this
  tab is syncing already, or nil if the library can't sync.

  The outcome is one of finished!, or :sealed when the browser only read
  (see step!). It's nil if the library can no longer sync by the time
  the sync would start. A running pull finishes first, since a device
  runs one step at a time."
  [store]
  (when (ready? @store)
    (or @running
        ;; naming the browser changes the store, whose watch then asks for
        ;; a sync, so this sync has to be running before that
        (reset! running
                (-> (js/Promise.all #js [@pulling @settling])
                    (.then #(named! store))
                    (.then #(app-library/caught-up! store))
                    (.then #(app-library/save! store))
                    (.then #(let [state @store]
                              (when (ready? state)
                                (step! store (backend (devices/way state))))))
                    (.then (fn [{:keys [sealed?] :as synced}]
                             (when synced
                               (let [outcome (finished! store synced)]
                                 (when (= :failed outcome)
                                   (check-permission! store))
                                 (schedule! store)
                                 (played-elsewhere! store)
                                 (schedule-pull! store)
                                 (refresh/refresh-if-due! store)
                                 (if (and sealed? (= :synced outcome))
                                   :sealed
                                   outcome)))))
                    (.catch (fn [e]
                              (tel/log! {:level :error :id :library/sync-failed :error e}
                                        "The library didn't sync")
                              :failed))
                    (.finally #(reset! running nil)))))))

;; WCAG 2.2, SC 4.1.3 Status Messages. Only a sync that the listener asked
;; for reports its status.
;; https://www.w3.org/WAI/WCAG22/Understanding/status-messages.html
(defn said!
  "Show `text` in the status line of Settings' Sync group, in `store`."
  [store text]
  (swap! store assoc :settings-status {:group :sync :text text}))

(defn asked!
  "Sync the library in `store` at the listener's request, and show how it
  goes in the status line of Settings' Sync group. Nothing is shown if no
  sync can run, e.g. when the listener syncs by hand."
  [store]
  (let [said #(said! store (devices/status-text %))]
    (when-let [syncing (sync! store)]
      (said :syncing)
      (.then syncing said))))

(defn moved!
  "Clear what this tab remembers of the sync store, i.e. its last listing
  and the playing documents that it has read, and the browser's note of
  documents there that it can't open. It's called when the browser
  starts syncing another way."
  []
  (reset! listed nil)
  (reset! heard {})
  (local/forget! seal-key))

(defn leave!
  "Stop syncing the library in `store` in this browser, at the listener's
  request, and show how it goes in the status line of Settings' Sync
  group. The device is retired in the sync store, so the other devices
  stop waiting for it. The library itself stays as it is.

  A browser that can't open the sealed documents of the other devices
  writes nothing, so it's retired in its own library alone."
  [store]
  (let [{:keys [seal] :as state} @store]
    (when (ready? state)
      (said! store "Stopping…")
      (-> (js/Promise.all #js [@running @pulling])
          (.then #(app-library/caught-up! store))
          (.then #(app-library/save! store))
          (.then #(library/leave! (:library @app-library/known)
                                  (when-not seal
                                    [(backend (devices/way state))])))
          (.then (fn [{:keys [library report]}]
                   (when (some (comp #{:sync/backend-failed} :id) report)
                     (throw (ex-info "The other devices weren't told" {:report report})))
                   (merged! store library)
                   (forget-playing! store (get-in library [:profile :device]))))
          (.then #(said! store "This browser no longer syncs."))
          (.catch (fn [e]
                    (tel/log! {:level :error :id :library/leave-failed :error e}
                              "The browser didn't leave the sync")
                    (said! store "Couldn't stop syncing.")))))))

(defn join!
  "Start syncing the library in `store` in this browser again, at the
  listener's request. A retired device can't come back, so the browser
  joins as a new device with the old one's name."
  [store]
  (let [state @store
        id    (device/random-id)
        name  (devices/own-name state)]
    (when (and (:library state) (devices/way state) (devices/left? state))
      ;; a library that's created anew takes its device id from
      ;; localStorage, so the new id goes there in case this one is lost
      (local/store! app-library/device-key id)
      (app-library/change! store {:operation [:devices/join id (if name {:name name} {})]})
      (asked! store))))

(defn sync-if-due!
  "Sync the library in `store` if a sync is due, and otherwise schedule
  the next one."
  [store]
  (if (due? @store)
    (sync! store)
    (schedule! store)))

;; Page Lifecycle API: hidden is the last state that a page reliably
;; reaches, e.g. before a phone suspends it, so an unsynced change is
;; synced right then rather than when it's due. Only a fetch with
;; keepalive outlives its page, and its body is limited to 64 KiB, which
;; is less than the document of a library in use. So if the page is closed
;; at once, the sync is lost, and the next start makes up for it.
;; https://developer.chrome.com/docs/web-platform/page-lifecycle-api
;; https://developer.mozilla.org/en-US/docs/Web/API/RequestInit#keepalive
;;
;; An episode that starts playing moves to the front of the queue and may
;; be new to the library. During playback that change would wait minutes
;; for its sync, and another device can't show an episode that isn't in
;; its library yet.
(defn sync-changes!
  "Sync the library in `store` if its profile has changed since the last
  sync, once this tab's running sync has finished. It's called when the
  page is hidden and when an episode starts playing."
  [store]
  (.then (js/Promise.resolve @running)
         #(when (library/unsynced? (:library @store))
            (sync! store))))

(defn changed!
  "React to the state in `store` changing from `old` to `new`. Sync if a
  sync is due, or schedule the next one, when the profile changed, or
  when the library started or stopped being able to sync or an episode
  started or stopped playing. The same goes for a change of the seal,
  e.g. when the other devices' documents were unsealed and the browser
  can write again. When this tab's audio element starts playing
  an episode, sync that change at once and start pulling. Write the
  playing document when player/told-anew? is true.

  While the browser can't open a sealed document, check the seal again
  when a device was removed, since that device's document no longer
  counts (see other-documents)."
  [store old new]
  (when (player/told-anew? (:player old) (:player new))
    (tell-devices! store))
  (when (player/began? (:player old) (:player new))
    (sync-changes! store)
    (schedule-pull! store))
  (when (and (:seal new)
             (not= (get-in old [:library :profile :retired])
                   (get-in new [:library :profile :retired])))
    (check-seal! store))
  (when-not (and (identical? (get-in old [:library :profile])
                             (get-in new [:library :profile]))
                 (= (ready? old) (ready? new))
                 (= (:seal old) (:seal new))
                 (= (playing? old) (playing? new)))
    (sync-if-due! store)))

(defn start!
  "Sync the library in `store` now, and keep it synced from then on: when
  the page becomes visible again, when it's hidden with an unsynced
  change, when an episode starts playing, and whenever a sync is due.
  Each sync schedules the pulls that follow it."
  [store]
  (runtime/watch! store ::changes (fn [old new] (changed! store old new)))
  (runtime/on-visible! #(sync! store))
  (runtime/on-hidden! #(sync-changes! store))
  (sync! store))
