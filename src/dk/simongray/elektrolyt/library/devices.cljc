(ns dk.simongray.elektrolyt.library.devices
  "This browser among the listener's devices, for the views: the way that
  it syncs, how its last sync went, and the devices by name."
  (:require [clojure.string :as str]
            [dk.simongray.mind-meld :as crdt]))

(defn way
  "The way that this browser syncs the library in `state`, as a map of its
  :kind, or nil while it has none. A browser syncs one way at a time, and
  the one kind so far is :server, the folder that the app's server keeps."
  [state]
  (when (get-in state [:server :sync-folder?])
    {:kind :server}))

(defn left?
  "Whether this browser has left the sync of the library in `state`, by
  itself or retired from another device."
  [{:keys [library] :as state}]
  (let [{:keys [device] :as profile} (:profile library)]
    (boolean (and profile (crdt/retired? profile device)))))

(defn syncs?
  "Whether this browser syncs the library in `state`: it has a way to
  sync, and it hasn't left."
  [state]
  (boolean (and (way state) (not (left? state)))))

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

;; mind-meld keeps no time of a device's last sync, since it would rewrite
;; every document at every sync. A device does stamp what it says of itself
;; when it merges news, and this browser notes the latest stamp that it
;; merged from each of the others.
;; https://github.com/simongray/podcast-clj/blob/master/doc/sync.md#devices
(defn others
  "The listener's other devices in `state` that haven't left, the one
  active last first, each a map of its :id, its :name if it has one, when
  it was :last-active as far as this browser knows, and whether it's
  :behind?, with changes of this browser still to merge."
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
  "The name of the device `id` among the devices of `state`, also once it
  has left, or nil before it has one."
  [{:keys [library] :as state} id]
  (get-in library [:profile :devices id :name]))

(defn own-name
  "The name of this browser among the devices of `state`, also once it has
  left, or nil before it has one."
  [{:keys [library] :as state}]
  (device-name state (get-in library [:profile :device])))

(defn renamed
  "The change that names this browser `s` for the other devices, or nil
  for a blank name."
  [s]
  (when-let [name (some-> s str/trim not-empty)]
    {:operation [:devices/describe {:name name}]}))

(defn removed
  "The change that retires the device `id` among the others of `state`,
  which the status line of the Sync group then says."
  [state id]
  (let [name (some #(when (= id (:id %)) (:name %)) (others state))
        text (str "Removed " (or name "the device") ".")]
    {:operation [:devices/retire id]
     :ui        #(assoc % :settings-status {:group :sync :text text})}))

;; podcast-clj keeps what the next sync starts from in the library, which
;; the tabs share, so that every tab says the same
(defn last-sync
  "How the last sync of the library in `state` went, in any tab: a map of
  the :at when it ended and whether it :failed?, or nil before the first."
  [{:keys [library] :as state}]
  (let [{:keys [at failures]} (:sync library)]
    (when at
      {:at at :failed? (pos? (or failures 0))})))

(defn status-text
  "What Settings says of a sync that the listener asked for, by how it
  stands: :syncing, :synced, :busy while another tab syncs, or else a
  failure."
  [outcome]
  (case outcome
    :syncing "Syncing…"
    :synced  "Synced."
    :busy    "Another tab is syncing."
    "Couldn't sync."))
