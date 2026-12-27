(ns dk.simongray.elektrolyt.library.ways
  "Choosing how this browser syncs: through a folder on this computer, a
  WebDAV folder on another server, documents carried by hand, or the sync
  folder of the app's server.

  The choice is saved in this browser's IndexedDB and shared by its tabs.
  It never goes in the profile, since an address, a password or a picked
  folder is no use to another device. What the listener entered for one
  kind is kept when they switch to another, so that switching back needs
  nothing entered again."
  (:require [cljs.reader :as reader]
            [clojure.string :as str]
            [dk.simongray.like-minded.store :as store]
            [dk.simongray.like-minded.store.encrypted :as encrypted]
            [dk.simongray.like-minded.store.folder :as folder]
            [dk.simongray.podcast.app.library :as library]
            [dk.simongray.wary-fetch.secret :as secret]
            [dk.simongray.wary-fetch.url :as url]
            [dk.simongray.elektrolyt.library :as app-library]
            [dk.simongray.elektrolyt.library.devices :as devices]
            [dk.simongray.elektrolyt.library.refresh :as refresh]
            [dk.simongray.elektrolyt.library.scope :as scope]
            [dk.simongray.elektrolyt.library.sync :as sync]
            [dk.simongray.elektrolyt.runtime :as runtime]
            [dk.simongray.elektrolyt.runtime.kept :as kept]
            [taoensso.telemere :as tel]))

(def way-key
  "The key that the browser saves its way of syncing under, for the
  library in use."
  (scope/scoped "sync-way"))

(def channel-name
  "The name of the BroadcastChannel where a tab announces that the
  listener changed how the browser syncs the library in use."
  (scope/scoped "dk.simongray.elektrolyt.ways"))

;; EDN can't hold a folder's handle, which IndexedDB clones as it is. Nor
;; can it hold the password and the passphrase, which are hidden in the
;; store so that no log prints them. They're saved next to the EDN.
(defn kept-object
  "The JavaScript object that the browser saves for `way`: the plain
  fields as EDN, with the folder's handle, the password and the passphrase
  beside it."
  [{:keys [handle password passphrase] :as way}]
  #js {:edn        (pr-str (dissoc way :handle :password :passphrase :permission))
       :handle     handle
       :password   (secret/reveal password)
       :passphrase (secret/reveal passphrase)})

(defn kept-way
  "The way that was saved as the JavaScript object `o`, with its password
  and its passphrase hidden again, or nil if `o` is nil."
  [^js o]
  (when o
    (cond-> (reader/read-string (.-edn o))
      (.-handle o)     (assoc :handle (.-handle o))
      (.-password o)   (assoc :password (secret/hide (.-password o)))
      (.-passphrase o) (assoc :passphrase (secret/hide (.-passphrase o))))))

(defn can-pick?
  "Whether this browser can pick a folder to sync through."
  []
  (exists? js/showDirectoryPicker))

(defn can-seal?
  "Whether this page can seal and open documents, which takes the
  browser's SubtleCrypto."
  []
  (some? (some-> js/globalThis .-crypto .-subtle)))

;; A saved way that can't be read may be a sealed one, or a folder of the
;; listener's own. Taking it for no way would send the library through
;; the server's folder in the clear. So the way that the tab has stays,
;; and a tab without one doesn't sync until the way is read or chosen.
(defn restore!
  "Read the saved way into the :way of `store`, together with the
  browser's current permission for its folder. Returns a promise. If the
  way can't be read, the :way stays as it is, or becomes one of the kind
  :unread, through which nothing syncs."
  [store]
  (-> (kept/kept! way-key)
      (.then (fn [o]
               (let [{:keys [handle] :as way} (kept-way o)]
                 (if handle
                   (.then (folder/query-permission! handle) #(assoc way :permission %))
                   way))))
      (.then #(swap! store assoc :way %))
      (.catch (fn [e]
                (tel/log! {:level :error :id :ways/restore-failed :error e}
                          "The way that this browser syncs wasn't read")
                (swap! store update :way #(or % {:kind :unread}))))))

;; A hidden or frozen page, or one in the back/forward cache, receives no
;; messages (see library/listen!), so a tab also reads the way again when
;; it's shown. The sync that runs at that moment waits for the read.
(defn follow!
  "Keep the :way of `store` in step with the browser's other tabs. The
  saved way is read again when another tab announces a change, when the
  page becomes visible, and when it comes back from the back/forward
  cache."
  [store]
  (let [place    #(select-keys (:way @store) [:kind :url :name])
        restored (fn []
                   (let [before (place)]
                     (reset! sync/settling
                             (.then (restore! store)
                                    #(when (not= before (place))
                                       (sync/moved!))))))]
    (runtime/on-message! channel-name (fn [_] (restored)))
    (runtime/on-visible! restored)
    (runtime/on-pageshow! restored)))

(defonce ^{:doc "The promise of this tab's last change of how the browser
  syncs. Each change waits for it, so that they're saved in order."}
  choosing
  (atom (js/Promise.resolve nil)))

;; Saving the way and starting the sync afresh take a moment. The store
;; has the new way at once, so that a second choice right after the first
;; starts from it and isn't undone when the first has been saved.
;;
;; A sync that's still running may have read from the old place. Its
;; result would bring the old sync cursor back after the restart, so the
;; restart waits for it.
(defn choose!
  "Save `way` as how this browser syncs the library in `store`, in this
  tab and its others, and sync that way from the start. That sync writes
  without reading first if `unsealed?` is true, i.e. when the listener
  has stopped sealing (see sync/step!).

  The `way` is the whole saved map, with the fields of every kind (see
  devices/way). Returns a promise of the first sync's outcome, or of nil
  if no sync runs through the way without the listener."
  ([store way]
   (choose! store way false))
  ([store way unsealed?]
   ;; what was found sealed was found in the old place
   (swap! store #(-> % (assoc :way way) (dissoc :way-draft :seal)))
   (swap! choosing
          (fn [earlier]
            (-> earlier
                (.then #(kept/keep! way-key (kept-object way)))
                (.then #(js/Promise.all #js [@sync/running @sync/pulling]))
                (.then (fn [_]
                         (sync/moved!)
                         (app-library/change! store {:operation [:sync/restart]})
                         (runtime/post! channel-name {:type :way})
                         (let [syncing (sync/sync! store)]
                           ;; the sync reaches its step later, and reads this then
                           (reset! sync/unsealed (boolean (and syncing unsealed?)))
                           syncing)))
                ;; a change that failed doesn't hold up the next one
                (.catch (fn [e]
                          (tel/log! {:level :error :id :ways/choose-failed :error e}
                                    "The way that this browser syncs wasn't changed")
                          :failed)))))))

;; A folder has to be picked first, and a WebDAV server needs an address.
;; Until the listener has done that, the browser keeps syncing as before,
;; since they may only be looking at the option.
(defn choose-kind!
  "Switch the library in `store` to the `kind` of way that the listener
  picked in Settings' menu, or to none for any other value. The switch is
  immediate if the browser has what the kind needs. If not, Settings asks
  for the folder or the address first. A saved way that couldn't be read
  is read again first, so that the choice isn't saved over it."
  [store kind]
  (let [{:keys [way] :as state} @store
        kind (#{:server :folder :webdav :files} kind)]
    (cond
      (= :unread (:kind way))
      (.then (restore! store)
             #(if (= :unread (get-in @store [:way :kind]))
                (sync/said! store "This browser still can't read how it syncs.")
                (choose-kind! store kind)))

      (= kind (:kind (devices/way state)))
      (swap! store dissoc :way-draft)

      (case kind
        :folder (:handle way)
        :webdav (:url way)
        true)
      (choose! store (assoc way :kind kind))

      :else
      (swap! store assoc :way-draft {:kind kind}))))

(defn drafted!
  "Save `value`, what the listener typed in the field `k` of the way that
  they're setting up, e.g. :url, in the draft in `store`. A password or a
  passphrase is hidden."
  [store k value]
  (swap! store assoc-in [:way-draft k]
         (if (#{:password :passphrase} k)
           (secret/hide value)
           (str/trim value))))

;; File System Access, showDirectoryPicker: the id makes the picker open
;; where the app last used it, and the call only works from a click
;; https://wicg.github.io/file-system-access/#api-showdirectorypicker
(defn pick-folder!
  "Open the browser's folder picker, which only works from a click, and
  sync the library in `store` through the folder that the listener picks."
  [store]
  (-> (js/showDirectoryPicker #js {:id "elektrolyt-sync" :mode "readwrite"})
      (.then (fn [^js handle]
               (choose! store (assoc (:way @store)
                                     :kind       :folder
                                     :handle     handle
                                     :name       (.-name handle)
                                     :permission :granted))))
      (.then #(sync/said! store (devices/status-text %)))
      (.catch (fn [e]
                ;; the listener closed the picker
                (when-not (= "AbortError" (.-name e))
                  (tel/log! {:level :error :id :ways/pick-failed :error e}
                            "The folder wasn't picked")
                  (sync/said! store "The folder couldn't be opened."))))))

(defn allow-folder!
  "Ask the browser to renew its permission for the folder that the library
  in `store` syncs through, which only works from a click. If the listener
  allows it, sync and tell the browser's other tabs."
  [store]
  (when-let [handle (:handle (devices/way @store))]
    (.then (folder/request-permission! handle)
           (fn [permission]
             (swap! store assoc-in [:way :permission] permission)
             (if (= :granted permission)
               (do (runtime/post! channel-name {:type :way})
                   (sync/asked! store))
               (sync/said! store "The browser wasn't allowed to use the folder."))))))

(defn connect!
  "Check the WebDAV folder that the listener entered in Settings (see
  devices/webdav-way) and, if the check passes, sync the library in
  `store` through it. The status line of Settings' Sync group shows the
  result, unless the listener has switched to another kind meanwhile."
  [store]
  (let [{:keys [way-draft] :as state} @store
        way    (devices/webdav-way (:way state) way-draft)
        still? #(let [state @store]
                  (= :webdav (or (get-in state [:way-draft :kind])
                                 (:kind (devices/way state)))))
        said   #(when (still?)
                  (sync/said! store %))]
    (if-not (url/web-url? (:url way))
      (said "That isn't the address of a folder on a server.")
      (do (said "Trying the server…")
          (-> (store/check! (sync/plain-store way))
              (.then (fn [{:keys [ok?] :as report}]
                       (cond
                         (not ok?) (said (devices/check-text report))
                         (still?)  (.then (choose! store way)
                                          #(said (devices/status-text %))))))
              (.catch (fn [e]
                        (tel/log! {:level :error :id :ways/connect-failed :error e}
                                  "The WebDAV folder wasn't tried")
                        (said (devices/check-text nil)))))))))

;; A passphrase is only checked when it opens a document. A wrong one
;; would go unnoticed while a sync has nothing new to read, and this
;; device would then seal its own document with it. So the passphrase is
;; tried on another device's sealed document before it's saved, where the
;; browser can reach the documents. By hand it can't, and a loaded folder
;; that doesn't open says so.
(defn seal!
  "Seal the sync documents of the library in `store` with the passphrase
  from the draft in Settings, then sync. A passphrase that doesn't open a
  sealed document that's already there is refused. The subscription list
  and the browser's playing document are deleted from the folder, since
  they would stay readable. The status line of Settings' Sync group shows
  how it went."
  [store]
  (let [{:keys [library way-draft] :as state} @store
        passphrase (:passphrase way-draft)
        way        (devices/way state)
        sealed     (assoc (:way state) :passphrase passphrase)
        said       #(sync/said! store %)]
    (cond
      (str/blank? (secret/reveal passphrase))
      (said "Enter a passphrase first.")

      ;; NIST SP 800-63B, 5.1.1.1: a memorized secret that the subscriber
      ;; chooses is at least 8 characters long
      ;; https://pages.nist.gov/800-63-3/sp800-63b.html#memsecret
      (< (count (secret/reveal passphrase)) 8)
      (said "A passphrase needs at least 8 characters.")

      (= :files (:kind way))
      (.then (choose! store sealed)
             #(said (if (= :failed %)
                      "Couldn't seal the documents."
                      "The documents that you save are sealed from now on.")))

      ;; a folder that the browser may not open yet
      (not (devices/runs? way))
      (said "Allow the browser to use the folder first.")

      :else
      (let [plain (sync/plain-store way)]
        (said "Trying the passphrase…")
        (-> (js/Promise.resolve ((:list plain)))
            (.then #(sync/seal-of way passphrase
                                  (sync/other-documents % (:profile library))))
            (.then (fn [seal]
                     (if (= :wrong seal)
                       (said "That passphrase doesn't open your other devices' documents.")
                       (.then (choose! store sealed)
                              (fn [outcome]
                                (said (devices/status-text outcome))
                                ;; the browser's playing document was
                                ;; written in the clear, and is written
                                ;; again sealed
                                (sync/forget-playing! store (get-in library [:profile :device]))
                                (-> (js/Promise.resolve ((:delete plain) library/opml-name))
                                    (.catch (constantly nil))))))))
            (.catch (fn [e]
                      (tel/log! {:level :error :id :ways/seal-failed :error e}
                                "The documents weren't sealed")
                      (said "Couldn't seal the documents."))))))))

(defn unseal!
  "Stop sealing the sync documents of the library in `store`, and sync.
  The browser forgets the passphrase and writes its documents as plain
  text from then on. If a sync ran, the status line of Settings' Sync
  group shows how it went.

  That sync writes the browser's document in the clear even beside the
  sealed documents of the other devices. Afterwards the browser only
  reads until they're unsealed too (see sync/step!). A browser whose
  passphrase didn't open their documents only forgets it."
  [store]
  (let [{:keys [way seal]} @store]
    (.then (choose! store (dissoc way :passphrase) (nil? seal))
           #(when %
              (sync/said! store (devices/status-text %))))))

;; In a browser that can't pick a folder, the listener saves the device's
;; document into the shared folder and loads the folder's files themselves.
;; See Folders in a browser in like-minded's notes on providers.
;; https://github.com/simongray/like-minded/blob/master/doc/providers.md#folders-in-a-browser-as-of-october-2026
(defn save-document!
  "Download this device's sync document for the library in `store`, with
  what the browser's other tabs have written, sealed if the browser has a
  passphrase. The listener puts the file in the folder that their devices
  share."
  [store]
  (sync/named! store)
  (let [passphrase (:passphrase (devices/way @store))]
    (-> (js/Promise.resolve (app-library/caught-up! store))
        (.then #(app-library/save! store))
        (.then (fn [_]
                 (let [{:keys [name body]} (library/document (:library @app-library/known))]
                   (.then (if passphrase
                            (encrypted/encrypt body passphrase)
                            (js/Promise.resolve body))
                          (fn [body]
                            (runtime/download! name body "application/edn")
                            (sync/said! store (str "Saved " name ".")))))))
        (.catch (fn [e]
                  (tel/log! {:level :error :id :ways/save-failed :error e}
                            "The browser's document wasn't saved")
                  (sync/said! store "Couldn't save the document."))))))

(defn load-files!
  "Pull the documents of the listener's other devices from `files` into
  the library in `store`, opening sealed ones with the browser's
  passphrase. The files are those of the shared folder, which the listener
  chose in a file input."
  [store files]
  (let [{given :library :as state} @store
        passphrase (:passphrase (devices/way state))
        backend    (library/backend (cond-> (folder/store files)
                                      passphrase (encrypted/store passphrase))
                                    {:name "files"})
        said       #(sync/said! store (devices/load-text
                                       (assoc % :passphrase? (some? passphrase))))]
    (if-not (some #(str/ends-with? (.-name ^js %) ".edn") files)
      (sync/said! store "That folder has no documents of your devices.")
      (do (sync/said! store "Reading the folder…")
          (-> (library/pull! given [backend])
              (.then (fn [{:keys [library report] :as pulled}]
                       (let [outcome (sync/finished! store pulled)]
                         ;; a show that another device subscribed to comes
                         ;; without its feed
                         (refresh/refresh-if-due! store)
                         (said {:outcome outcome
                                :report  report
                                :new?    (not= (:profile library) (:profile given))}))))
              (.catch (fn [e]
                        (tel/log! {:level :error :id :ways/load-failed :error e}
                                  "The folder's documents weren't read")
                        (said {:outcome :failed}))))))))
