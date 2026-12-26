(ns dk.simongray.elektrolyt.library.devices
  "This browser as one of the listener's devices: how it syncs, how its
  last sync went, and what the devices are called. The functions are pure,
  for the views and for the code that syncs."
  (:require [clojure.string :as str]
            [dk.simongray.mind-meld :as crdt]
            [dk.simongray.wary-fetch.url :as url]))

;; A browser syncs one way at a time, so that no two ways have to be kept
;; in step. Joplin does the same with its sync target, and AntennaPod with
;; its provider.
;; https://joplinapp.org/help/apps/sync/
;; https://antennapod.org/documentation/general/synchronization
(defn way
  "How this browser syncs the library in `state`: a map of the :kind and
  what that kind needs, or nil if the browser has no way to sync. It's
  the :way that the listener chose in this browser. Without a choice,
  it's the sync folder of the app's server, if the server has one.

  The kinds are:

  - :server, the sync folder of the app's server, with its :path where
    the server keeps a folder for each listener
  - :folder, a folder on this computer that the listener picked, with its
    :handle, its :name and the browser's :permission for it
  - :webdav, a WebDAV folder on another server, with its :url, and a
    :username and :password if the server asks for them
  - :files, documents that the listener saves and loads by hand

  A way of any kind can have a :passphrase, which seals its documents.
  The map also holds what the listener entered for the other kinds, so
  that switching back to a kind needs nothing entered again. A way of
  the kind :unread is one that the browser saved and couldn't read, and
  nothing syncs through it."
  [{chosen :way :as state}]
  (let [kind (:kind chosen)
        path (get-in state [:server :sync-path])]
    (cond
      (and kind (not= :server kind))
      chosen

      (get-in state [:server :sync-folder?])
      (cond-> (assoc chosen :kind :server)
        path (assoc :path path)))))

(defn kinds
  "The kinds that the listener can choose between in `state`, in the order
  of the menu: the server's sync folder if it has one, a folder if the
  browser can pick one, a WebDAV folder, and by hand."
  [state]
  (cond-> []
    (get-in state [:server :sync-folder?]) (conj :server)
    (:can-pick? state)                     (conj :folder)
    true                                   (conj :webdav :files)))

(defn runs?
  "Whether the browser can sync through `way` without the listener's help.
  A folder needs the browser's permission, which can lapse between visits,
  and syncing by hand always needs the listener."
  [{:keys [kind permission] :as way}]
  (case kind
    (:server :webdav) true
    :folder           (= :granted permission)
    false))

;; RFC 4918, 5.2: the address of a WebDAV collection ends in a slash
;; https://www.rfc-editor.org/rfc/rfc4918#section-5.2
(defn folder-url
  "The folder address `s` with a slash at its end, or nil if `s` is blank."
  [s]
  (when-let [s (not-empty s)]
    (cond-> s
      (not (str/ends-with? s "/")) (str "/"))))

;; A saved password is only ever sent to the server that the listener
;; entered it for, going by the origin of the address. A password manager
;; decides where to fill one in the same way.
;; https://www.w3.org/TR/credential-management-1/#security-origin-confusion
(defn webdav-way
  "The WebDAV way to try when the listener presses Connect: `kept`, the
  way that the browser has saved, with the fields that they changed, the
  `draft`, on top. The saved password is used only if the address still
  has the same origin, and a blank user name means no credentials."
  [kept {:keys [url username password] :as draft}]
  (let [url      (folder-url (or url (:url kept)))
        username (not-empty (or username (:username kept)))
        password (or password
                     (when (url/same-origin? url (:url kept))
                       (:password kept)))]
    (cond-> (-> (dissoc kept :username :password)
                (assoc :kind :webdav :url url))
      username (assoc :username username :password password))))

;; The messages of like-minded's check are written for a developer.
;; Settings has its own for the three things that a listener can fix: the
;; address, the credentials and the folder's permissions. A server that
;; accepts a stale write can still sync, so that check is skipped.
(defn check-text
  "The message that Settings shows for `report`, the result of
  like-minded's check of a WebDAV folder that failed. It goes by the
  first check that failed. A nil report, from a check that threw, gets
  the message for an address that can't be reached."
  [{:keys [checks] :as report}]
  (case (some #(when-not (:ok? %) (:id %))
              (remove (comp #{:store/conflicts} :id) checks))
    :store/authenticated
    "The server refused that user name and password."

    (:store/listing :store/put :store/fetch :store/delete)
    "The server answered, but the folder can't be read and written there."

    (str "Couldn't reach that address from this page. The server may be down, "
         "or it may not let the pages of other sites in.")))

;; A browser has SubtleCrypto only on a page served over HTTPS or from
;; localhost, so a page over plain HTTP can neither seal nor open
;; https://w3c.github.io/webcrypto/#crypto-interface
(defn seal-text
  "The message that Settings shows when this browser can't read the
  sealed documents of the listener's other devices, or nil. The `seal` is
  :needed when the browser has no passphrase, :wrong when it has another
  one, and nil when nothing is wrong. Where `can-seal?` is false, the
  message says that the page can't open sealed documents at all."
  [seal can-seal?]
  (cond
    (nil? seal)
    nil

    (not can-seal?)
    (str "Your other devices' documents are sealed. This page can't open "
         "them, since it isn't served over HTTPS, so this browser doesn't "
         "sync with them.")

    (= :wrong seal)
    (str "This browser's passphrase doesn't open your other devices' "
         "documents. Enter the one that they use.")

    :else
    (str "Your other devices' documents are sealed. Enter their passphrase "
         "to sync with them.")))

;; A sync client such as Dropbox takes seconds to minutes to carry a file
;; to the other devices, and it keeps every version of the file. So a
;; device writes what it's playing only where the others fetch it from a
;; server themselves. A WebDAV server may keep versions too, but Nextcloud
;; thins them out as they age.
;; https://docs.nextcloud.com/server/latest/user_manual/en/files/version_control.html
(defn live?
  "Whether devices that sync through `way` see each other's writes within
  seconds, because each of them fetches from the same server."
  [{:keys [kind] :as way}]
  (contains? #{:server :webdav} kind))

(defn left?
  "Whether this browser has stopped syncing the library in `state`: the
  listener stopped it here, or removed it from another device."
  [{:keys [library] :as state}]
  (let [{:keys [device] :as profile} (:profile library)]
    (boolean (and profile (crdt/retired? profile device)))))

(defn syncs?
  "Whether this browser syncs the library in `state` without the
  listener's help: its way runs (see runs?), and it hasn't left."
  [state]
  (boolean (and (runs? (way state)) (not (left? state)))))

;; Only Chrome and Edge have navigator.userAgentData, so the name comes
;; from the user agent string, which every browser has. Edge's string names
;; Chrome and Safari too, Chrome's names Safari, and Android's names Linux,
;; hence the order.
;; https://developer.mozilla.org/en-US/docs/Web/API/Navigator/userAgentData
;; https://developer.mozilla.org/en-US/docs/Web/API/Navigator/userAgent
(defn default-name
  "A name for the browser with the `user-agent` string, e.g. \"Firefox on
  Mac\", until the listener gives it another."
  [user-agent]
  (let [found    (fn [names]
                   (some (fn [[re s]] (when (re-find re user-agent) s)) names))
        browser  (found [[#"Firefox/|FxiOS/" "Firefox"]
                         [#"Edg/|EdgA/|EdgiOS/" "Edge"]
                         [#"Chrome/|CriOS/" "Chrome"]
                         [#"Safari/" "Safari"]])
        platform (found [[#"iPhone" "iPhone"]
                         [#"iPad" "iPad"]
                         [#"Android" "Android"]
                         [#"Windows" "Windows"]
                         [#"Macintosh" "Mac"]
                         [#"CrOS" "ChromeOS"]
                         [#"Linux" "Linux"]])]
    (if (and browser platform)
      (str browser " on " platform)
      (or browser platform "A browser"))))

;; A profile holds no time of a device's last sync, since that would
;; rewrite every document at every sync. A device does timestamp its own
;; entry when it merges something new, and this browser records the latest
;; timestamp that it has merged from each of the others.
;; https://github.com/simongray/podcast-clj/blob/master/doc/sync.md#devices
(defn others
  "The listener's other devices in `state` that still sync, the most
  recently active first. Each is a map of:

  - :id
  - :name, if the device has one
  - :last-active, the latest time that this browser knows of
  - :behind?, whether the device has yet to merge changes of this browser"
  [{:keys [library] :as state}]
  (when-let [{me :device :as profile} (:profile library)]
    (let [devices (crdt/devices profile)
          behind  (crdt/lagging profile)
          seen    (get-in devices [me :seen])]
      (->> (for [[id {:keys [name updated-at]}] (dissoc devices me)]
             {:id          id
              :name        name
              :last-active (crdt/later-inst updated-at (get seen id))
              :behind?     (contains? behind id)})
           (sort-by #(- (or (some-> % :last-active inst-ms) 0)))))))

(defn device-name
  "The name of the device `id` in `state`, or nil if it has none. A device
  that has left keeps its name."
  [{:keys [library] :as state} id]
  (get-in library [:profile :devices id :name]))

(defn own-name
  "This browser's name among the devices in `state`, or nil if it has
  none. The browser keeps its name after it has left."
  [{:keys [library] :as state}]
  (device-name state (get-in library [:profile :device])))

(defn renamed
  "The change that renames this browser to `s` for every device, or nil if
  `s` is blank."
  [s]
  (when-let [name (some-> s str/trim not-empty)]
    {:operation [:devices/describe {:name name}]}))

(defn removed
  "The change that removes the device `id` from the sync of `state`, and
  reports it in the status line of Settings' Sync group."
  [state id]
  (let [name (some #(when (= id (:id %)) (:name %)) (others state))
        text (str "Removed " (or name "the device") ".")]
    {:operation [:devices/retire id]
     :ui        #(assoc % :settings-status {:group :sync :text text})}))

;; The result of the last sync is saved in the library, which the tabs
;; share, so every tab shows the same
(defn last-sync
  "The result of the last sync of the library in `state`, from any tab: a
  map of :at, when it ended, and :failed?. It's nil before the first
  sync."
  [{:keys [library] :as state}]
  (let [{:keys [at failures]} (:sync library)]
    (when at
      {:at at :failed? (pos? (or failures 0))})))

(defn status-text
  "The message that Settings shows for a sync that the listener asked
  for, by its `outcome`: :syncing, :synced, :busy while another tab
  syncs, :sealed for a browser that wrote nothing since it can't open
  the other devices' sealed documents, and anything else for a failure."
  [outcome]
  (case outcome
    :syncing "Syncing…"
    :synced  "Synced."
    :busy    "Another tab is syncing."
    :sealed  "This browser wrote nothing, since your other devices' documents are sealed."
    "Couldn't sync."))

(defn load-text
  "The message that Settings shows after the listener loaded their shared
  folder by hand. The `load` is a map of the :outcome of the pull, its
  :report, whether it brought anything :new?, and whether the browser
  opened the documents with a :passphrase?.

  A document that was skipped gets a message of its own, since the folder
  would otherwise seem to have nothing new."
  [{:keys [outcome report new? passphrase?] :as load}]
  (cond
    (= :busy outcome)
    (status-text :busy)

    (not= :synced outcome)
    (if passphrase?
      "The folder couldn't be read with this browser's passphrase."
      "The folder couldn't be read.")

    (some (comp #{:sync/unreadable-document :sync/other-kind :sync/newer-format} :id)
          report)
    "A document in the folder couldn't be read."

    new?
    "Loaded the folder."

    :else
    "The folder had nothing new."))
