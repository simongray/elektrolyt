(ns dk.simongray.elektrolyt.library.settings.ui
  "The views of the Settings page.

  Each change applies at once with no Save button, following NN/g,
  Microsoft and GNOME.
  https://www.nngroup.com/articles/toggle-switch-guidelines/
  https://learn.microsoft.com/en-us/windows/apps/design/app-settings/guidelines-for-app-settings"
  (:require [dk.simongray.elektrolyt.library.devices :as devices]
            [dk.simongray.elektrolyt.library.saves.ui :as saves-ui]
            [dk.simongray.elektrolyt.library.settings :as settings]
            [dk.simongray.elektrolyt.player :as player]
            [dk.simongray.elektrolyt.search :as search]
            [dk.simongray.elektrolyt.ui.controls :as controls-ui]
            [dk.simongray.elektrolyt.ui.icons :as icons]
            [dk.simongray.elektrolyt.ui.notices :as notices]
            [dk.simongray.elektrolyt.ui.routes :as routes]
            [dk.simongray.elektrolyt.ui.rows :as rows]
            [dk.simongray.elektrolyt.ui.setting :as setting]
            [dk.simongray.elektrolyt.ui.text :as text]
            [dk.simongray.elektrolyt.ui.time :as time-ui]))

;; WCAG 2.2, SC 4.1.3 Status Messages: the outcome of an action that the
;; page doesn't otherwise show, in a status line under the group's rows.
;; The line is there before it has any text. A failure is a notice that the
;; listener can dismiss beside it, announced by what failed.
(defn status
  "The status line of the settings group `k`, with the status in `state`
  if it's that group's, or the notice of the group's failure."
  [state k]
  (let [{:keys [group text error?]} (:settings-status state)
        ours?                       (= k group)]
    (list
     [:p.settings-status {:role "status"} (when (and ours? (not error?)) text)]
     (when (and ours? error?)
       (notices/line {:dismiss [[:store/assoc :settings-status nil]]
                      :refocus (str "#" (name k))}
                     text
                     nil)))))

(defn group-href
  "The path of the group of settings named `k`, e.g. \"/settings#search\"."
  [k]
  (routes/href :route/settings nil nil (name k)))

(defn switch
  "A switch as setting/switch makes it with the `id`, `label`, `hint` and
  `on?`, whose change sets the listener's preference `k`."
  [id label hint on? k]
  (setting/switch id label hint on? [:settings/prefer k [:event/target-checked]]))

(defn appearance
  "The settings of the app's colours in `state`: the paper, the contrast,
  colours from artwork, the player's colour and colours in the navigation.
  With e-paper, the paper is the only one."
  [state]
  (setting/group
   :appearance "Appearance"
   (setting/rows
    (setting/choice "paper" "Paper" settings/appearances
                    (settings/appearance state)
                    [:settings/appear [:event/target-keyword]])
    ;; e-paper has one contrast and no colours, so the rest doesn't apply
    (when-not (settings/paper? state)
      (list
       (setting/choice "contrast" "Contrast" settings/contrasts
                       (settings/preference state ::settings/contrast)
                       [:settings/prefer ::settings/contrast [:event/target-keyword]])
       (switch "artwork-colours" "Colours from the artwork"
               (str "The player takes its colours from the artwork of what "
                    "plays, and a show's page from the show's artwork. "
                    "Otherwise the player keeps the app's own dark grey, and a "
                    "show's page the app's own colours.")
               (settings/artwork-colors? state) ::settings/artwork-colors?)
       (setting/choice "player-colour" "Player colour" settings/player-colors
                       (settings/player-color state)
                       [:settings/prefer ::settings/player-color [:event/target-keyword]])
       (setting/choice "navigation-colours" "Colours in the navigation" settings/navigation-palettes
                       (settings/navigation-palette state)
                       [:settings/prefer ::settings/navigation-palette [:event/target-keyword]]))))))

(defn playback
  "The playback settings in `state`."
  [state]
  (let [{:keys [skip-back skip-forward playback-rate continuous? track-buttons]}
        (settings/preferences state)]
    (setting/group
     :playback "Playback"
     (setting/rows
      (setting/choice "skip-back" "Skip back"
                      (for [s (settings/skip-options skip-back)] [s (str s " seconds")])
                      skip-back [:settings/prefer :skip-back [:event/target-number]])
      (setting/choice "skip-forward" "Skip forward"
                      (for [s (settings/skip-options skip-forward)] [s (str s " seconds")])
                      skip-forward [:settings/prefer :skip-forward [:event/target-number]])
      (setting/choice "speed" "Speed" (player/speed-options playback-rate)
                      playback-rate [:settings/prefer :playback-rate [:event/target-number]])
      (switch "continuous" "Continuous play"
              (str "When an episode ends and the queue has no other, the next "
                   "episode of its show plays.")
              continuous? :continuous?)
      (switch "autoplay" "Autoplay"
              (str "When an episode ends and neither the queue nor Continuous "
                   "play has another, the first of More like your queue plays.")
              (settings/autoplay? state) ::settings/autoplay?)
      (setting/choice "track-buttons" "Next and previous on the lock screen go to"
                      settings/track-buttons
                      track-buttons [:settings/prefer :track-buttons [:event/target-keyword]])))))

(defn recommendations
  "The settings of the recommendations in `state`."
  [state]
  (setting/group
   :recommendations "Recommendations"
   (setting/rows
    (switch "explicit-picks" "Explicit episodes"
            (str "Unless this is on, recommendations are explicit only under "
                 "an explicit episode or show, and at the end of a queue that "
                 "has one.")
            (settings/explicit-picks? state) ::settings/explicit-picks?))))

(defn directory-row
  "The row of the directory `source` at index `i`, `on?` or off, with the
  buttons that move it among the `n` that are on. Unless `index?`, the
  Podcast Index's row notes that the server doesn't sign its requests."
  [n index? i [source on?]]
  (let [title (search/source-name source)
        id    (str "directory-" (name source))
        hint? (and (= :podcastindex source) (not index?))]
    [:li.setting {:replicant/key source}
     [:label {:for id} title]
     (when hint?
       [:p {:id (setting/hint-id id)}
        "This server doesn't sign the requests to it, so a search here leaves it out."])
     [:div.setting-control
      (when on?
        (rows/move-buttons title (inc i) n
                           #(str id "-" (name %))
                           #(vector :settings/move-source source %)))
      ;; the key keeps the same switch as the arrows come and go, so that its
      ;; knob slides
      (setting/switch-input
       id on?
       (cond-> {:replicant/key "switch"
                :on            {:change [[:settings/search-source source [:event/target-checked]]
                                         [:page/focus id]]}}
         hint? (assoc :aria-describedby (setting/hint-id id))))]]))

;; Kagi's lenses: only those turned on in the settings appear while
;; searching
;; https://help.kagi.com/kagi/settings/lenses.html
(defn search-directories
  "The directories in `state` that the listener turns on, off and
  rearranges: those that a search asks, in the order of their results,
  and then the others."
  [state]
  (let [listed (settings/directory-rows state)
        n      (count (filter second listed))
        index? (get-in state [:server :podcastindex?])]
    (setting/group
     :search "Search"
     [:p "A search asks each directory that's on, and shows what each "
      "found in a list of its own, in this order."]
     [:ol.setting-rows {:role "list"}
      (map-indexed (partial directory-row n index?) listed)])))

(defn special
  "The settings in `state` for particular shows: whether DR's podcasts take
  episodes from drpodcast.nu, and a search finds DR's programmes there that
  have no podcast."
  [state]
  (setting/group
   :special "Special settings"
   (setting/rows
    (switch "alternative-feeds" "Episodes from drpodcast.nu"
            (str "DR's podcasts also get the episodes that drpodcast.nu "
                 "republishes from DR's radio, which DR's own feeds leave out "
                 "or have later. A search finds the programmes that DR "
                 "publishes no podcast of there too.")
            (settings/alternative-feeds? state) ::settings/alternative-feeds?))))

;; AntennaPod, Pocket Casts and Castro all import and export OPML
;; https://antennapod.org/documentation/
;; https://support.pocketcasts.com/article/opml-import/
;; https://castro.fm/support/import-subscriptions
(defn subscriptions
  "The import and export of the listener's subscriptions as OPML, with the
  status in `state`."
  [state]
  (setting/group
   :subscriptions "Subscriptions"
   (setting/rows
    (setting/file "opml-import" "Import from an OPML file"
                  (str "The shows of the file join your library, e.g. from the "
                       "export of another podcast app.")
                  {:accept ".opml,.xml,text/x-opml,application/xml,text/xml"
                   :on     {:change [[:opml/import]]}})
    (setting/action "opml-export" "Export as an OPML file"
                    "A file of the shows in your library, for another podcast app."
                    [controls-ui/button {:icon             icons/download-simple
                                         :aria-describedby (setting/hint-id "opml-export")
                                         :on               {:click [[:opml/export]]}}
                     "Export" [:span.visually-hidden " as OPML"]]))
   (status state :subscriptions)))

(defn date-time
  "The date and the time of day of the instant `inst`, as a time element."
  [inst]
  [:time {:datetime (time-ui/date-attribute inst)}
   (time-ui/date-text inst) " at " (time-ui/time-text inst)])

(defn last-synced
  "The Sync group's sentence about `last-sync`, a map from
  devices/last-sync: when this browser last synced, or that it couldn't."
  [{:keys [at failed?] :as last-sync}]
  (cond
    (nil? last-sync) "This browser hasn't synced yet."
    failed?          (list "This browser couldn't sync on " (date-time at)
                           ". It tries again by itself.")
    :else            (list "This browser last synced on " (date-time at) ".")))

(def kind-names
  "The menu's name for each kind of way, for none, and for a way that the
  browser saved and couldn't read."
  {:server "This server"
   :folder "A folder"
   :webdav "WebDAV"
   :files  "By hand"
   :none   "Nothing"
   :unread "Not known"})

(def kind-hints
  "The hint under the menu for each kind of way, for none, and for a way
  that the browser saved and couldn't read."
  {:server (str "A folder that the app's server keeps. Each browser that "
                "opens the app here is one of your devices.")
   :folder (str "A folder on this computer that a sync client keeps in step "
                "on your devices, e.g. Dropbox or iCloud Drive.")
   :webdav (str "A folder on a server of yours, e.g. Nextcloud. The server "
                "has to let this page in.")
   :files  (str "For a browser that can't open a folder. You save and load "
                "the documents yourself.")
   :none   "This browser doesn't sync."
   :unread (str "This browser couldn't read how it syncs, so it doesn't "
                "sync. Load the page again, or choose a way to try again.")})

;; The folder picker only opens from a click. The browser's permission for
;; the folder can lapse between visits, and renewing it takes a click too.
;; https://developer.chrome.com/docs/capabilities/web-apis/file-system-access#stored_file_or_directory_handles_and_permissions
(defn folder-row
  "The row of the sync folder in `way`, or of a folder still to pick if
  `way` is nil: the folder's name, the button that picks one, and the
  button that renews the browser's permission if it has lapsed."
  [{:keys [name permission] :as way}]
  (let [lapsed? (and way (not= :granted permission))]
    (setting/action "sync-folder" "Folder"
                    (cond
                      (nil? way) "None chosen yet."
                      lapsed?    (str "The browser needs your permission for " name " again.")
                      :else      name)
                    (when lapsed?
                      (setting/button "sync-folder" [:ways/allow] "Allow"))
                    (setting/button "sync-folder" [:ways/pick]
                                    (if way "Choose another" "Choose a folder")))))

;; Nextcloud and Fastmail both issue app passwords for WebDAV, which the
;; listener can revoke without changing their own password
;; https://github.com/simongray/like-minded/blob/master/doc/providers.md#webdav-servers-as-of-september-2026
(defn webdav-rows
  "The rows of the WebDAV folder in `way`, with what the listener has typed
  since, the `draft`, on top: fields for the address, the user name and
  the password, and the button that tries them."
  [{:keys [url username] :as way} draft]
  (let [as-typed {:autocapitalize "none" :spellcheck "false"}]
    (list
     (setting/text "sync-address" "Address"
                   "The WebDAV address of the folder, which the server's own settings show."
                   (:url draft url)
                   [:ways/draft :url [:event/target-value]]
                   (assoc as-typed :inputmode "url"))
     (setting/text "sync-username" "User name" nil
                   (:username draft username)
                   [:ways/draft :username [:event/target-value]]
                   (assoc as-typed :autocomplete "username"))
     (setting/text "sync-password" "Password"
                   "An app password, where the server gives them. It's kept in this browser."
                   nil
                   [:ways/draft :password [:event/target-value]]
                   {:type "password" :autocomplete "current-password"})
     (setting/action "sync-connect" "Sync through this folder"
                     "Tries the folder first, by writing a document and removing it."
                     (setting/button "sync-connect" [:ways/connect] "Connect")))))

(defn by-hand-rows
  "The rows for syncing by hand: the button that saves this browser's
  document, and the file input that loads the shared folder."
  []
  (list
   (setting/action "sync-save" "Save this browser's document"
                   (str "Saves a file to put in the folder that your devices "
                        "share. Save again when you've listened here.")
                   [controls-ui/button {:icon             icons/download-simple
                                        :aria-describedby (setting/hint-id "sync-save")
                                        :on               {:click [[:ways/save]]}}
                    "Save"])
   (setting/file "sync-load" "Load the folder"
                 "Reads the documents of your other devices from it."
                 {:webkitdirectory true
                  :multiple        true
                  :on              {:change [[:ways/load]]}}
                 "Choose the folder")))

;; The key comes from the passphrase alone, and each document carries its
;; own salt, so there's no key file and nobody can reset a passphrase
;; https://github.com/simongray/like-minded/blob/master/doc/reference.md#the-encrypted-envelope
(defn seal-rows
  "The rows for sealing the sync documents, given `state` and `way`, the
  map from devices/way, or nil for no rows.

  A browser with a passphrase that works gets an Unseal button. Otherwise
  the rows are a passphrase field and a Seal button, with a hint that says
  so when the browser can't read the sealed documents of other devices.
  With a passphrase that doesn't open them, Unseal is offered too. A page
  that can't seal only gets a row when other devices' documents are
  sealed."
  [{:keys [seal can-seal?] :as state} {:keys [passphrase] :as way}]
  (let [trouble (devices/seal-text seal can-seal?)]
    (cond
      (nil? way)
      nil

      (not can-seal?)
      (when trouble
        (setting/action "sync-seal" "Sealed documents" trouble))

      (and passphrase (not trouble))
      (setting/action "sync-seal" "The documents are sealed"
                      (str "This browser keeps the passphrase. Your other "
                           "devices need the same one.")
                      (setting/button "sync-seal" [:ways/unseal] "Unseal"))

      :else
      (list
       (setting/text "sync-passphrase" "Passphrase"
                     (or trouble
                         (str "Seals the documents, so that whoever keeps the "
                              "folder can't read them. Every device needs the "
                              "same passphrase, and nobody can recover it."))
                     nil
                     [:ways/draft :passphrase [:event/target-value]]
                     {:type "password" :autocomplete "off"})
       (setting/action "sync-seal" "Seal the documents"
                       (when (devices/runs? way)
                         (str "The subscription list is removed from the "
                              "folder, since other apps couldn't read it "
                              "sealed."))
                       (setting/button "sync-passphrase" [:ways/seal] "Seal")
                       (when passphrase
                         (setting/button "sync-passphrase" [:ways/unseal] "Unseal")))))))

(defn way-rows
  "The rows for how this browser syncs in `state`: the menu of kinds, and
  under it the rows of the selected kind, e.g. its folder, and the rows
  for sealing its documents. The selected kind is the one that the
  listener is setting up, if any, and otherwise the one that the browser
  syncs through."
  [state]
  (let [{:keys [way-draft]} state
        way   (devices/way state)
        kind  (or (:kind way-draft) (:kind way) :none)
        kinds (cond->> (devices/kinds state)
                (not (get-in state [:server :sync-folder?])) (cons :none)
                (= :unread kind)                             (cons :unread))
        ;; nothing is known of a way that couldn't be read
        own   (when (and (= kind (:kind way)) (not= :unread kind))
                way)
        named (get-in state [:server :listener])]
    (list
     (setting/row "sync-way"
                  [:label {:for "sync-way"} "Sync through"]
                  (if (and named (= :server kind))
                    (str "The folder that the app's server keeps for " named
                         ". Each browser that opens the app here as you is "
                         "one of your devices.")
                    (kind-hints kind))
                  (controls-ui/select "sync-way" (map (juxt identity kind-names) kinds) kind
                                      [:ways/kind [:event/target-keyword]]
                                      {:aria-describedby (setting/hint-id "sync-way")}))
     (case kind
       :folder (folder-row own)
       :webdav (webdav-rows own way-draft)
       :files  (by-hand-rows)
       nil)
     ;; a kind that's still being set up has no documents to seal
     (seal-rows state own))))

(defn own-row
  "The row of this browser among the devices in `state`: a field with its
  name, which the listener can change."
  [state]
  (setting/text "device-name" "This browser"
                "The name that your other devices show for it."
                (devices/own-name state)
                [:devices/rename [:event/target-value]]
                {}))

;; WhatsApp lists the linked devices with the time that each was last
;; active. A device can be logged out from the list or from the device
;; itself, which here are Remove and Stop syncing.
;; https://faq.whatsapp.com/378279804439436
;;
;; The app's server can be a device too. A device that's removed can't
;; come back under its id, and the server has no Settings to join again
;; from, so its devices have no Remove button.
(defn device-row
  "The row of `device`, one of the listener's other devices from
  devices/others: its name, when it was last active, and the button that
  removes it, unless the device is the `servers-own?`."
  [{:keys [id name last-active behind?] :as device} servers-own?]
  (let [row-id (str "device-" id)
        title  (or name "A browser without a name")]
    (setting/action row-id title
                    (list (when last-active
                            (list "Last active on " (date-time last-active) ". "))
                          (when behind?
                            "It hasn't caught up with this browser."))
                    (when-not servers-own?
                      [controls-ui/button {:icon             icons/x
                                           :aria-describedby (setting/hint-id row-id)
                                           :on               {:click [[:devices/remove id]]}}
                       "Remove" [:span.visually-hidden " " title]]))))

;; AntennaPod and Kasts sync with gpodder.net, or with another server that
;; has the same API, whose address the listener enters in the app
;; https://antennapod.org/documentation/general/synchronization
(defn gpodder-row
  "The row that tells the listener that other podcast apps can sync with
  the app's server, given `state` and `way`, the map from devices/way.
  It's nil unless the server serves the gpodder API and the browser syncs
  through the server's folder without a passphrase, since the server
  can't read sealed documents."
  [state {:keys [kind passphrase] :as way}]
  (when (and (get-in state [:server :gpodder?])
             (= :server kind)
             (not passphrase))
    (setting/action "sync-gpodder" "Other podcast apps"
                    (str "AntennaPod, Kasts and other apps that sync with "
                         "gpodder.net can share your subscriptions and play "
                         "progress. Give them this server's address as their "
                         "sync server, with any user name and password."))))

;; Firefox's settings pair the two in the same way: sync runs on its own
;; at intervals, and a Sync now button runs one at once
;; https://support.mozilla.org/en-US/kb/how-do-i-set-sync-my-computer
;;
;; All the rows share one container. When the devices had a list of their
;; own between two containers, Chrome 152 stopped drawing the first
;; container's rows once the list gained a row, until something else
;; triggered a layout.
(defn syncing
  "The Sync group for `state`: when this browser last synced, a button
  that syncs now, how it syncs, the listener's devices, and a button that
  stops syncing. Sync now and Stop syncing are left out when the browser
  doesn't sync on its own, e.g. when the listener syncs by hand. A browser
  that has left the sync gets a button that joins it again instead."
  [state]
  (let [way   (devices/way state)
        runs? (devices/runs? way)]
    (setting/group
     :sync "Sync"
     [:p "Your subscriptions, queue, play progress and most settings follow "
      "you to your other devices that sync the same way. A device that you "
      "remove stops syncing until you turn sync on again there."]
     (if (devices/left? state)
       (setting/rows
        (setting/action "sync-join" "This browser doesn't sync"
                        (str "You stopped it here, or removed this browser on "
                             "another device. Its library stays as it is.")
                        (setting/button "sync-join" [:devices/join] "Sync again")))
       (setting/rows
        (when runs?
          (setting/action "sync-now" "Sync with your other devices"
                          (last-synced (devices/last-sync state))
                          [controls-ui/button {:icon             icons/arrows-clockwise
                                               :aria-describedby (setting/hint-id "sync-now")
                                               :on               {:click [[:library/sync]]}}
                           "Sync now"]))
        (way-rows state)
        (when way
          (list (own-row state)
                (let [servers (set (get-in state [:server :own-devices]))]
                  (for [device (devices/others state)]
                    (device-row device (contains? servers (:id device)))))))
        (gpodder-row state way)
        (when runs?
          (setting/action "sync-leave" "Stop syncing in this browser"
                          (str "Its library stays as it is, and your other "
                               "devices stop waiting for it.")
                          (setting/button "sync-leave" [:devices/leave] "Stop syncing")))))
     (status state :sync))))

;; Storage Standard, sections 7.1 and 8: a browser can clear a site's
;; storage when the device runs low, unless the site asks it to persist
;; https://storage.spec.whatwg.org/#persistence
;; https://developer.mozilla.org/en-US/docs/Web/API/StorageManager/estimate
(defn keeping
  "The row of how this browser keeps the library, from its `storage`, with
  the button that asks it to keep the library when it may not."
  [{:keys [supported? persisted?] :as storage}]
  (let [row (partial setting/action "keeping-the-library" "Keeping the library")]
    (cond
      (nil? storage)   (row "Asking the browser…")
      (not supported?) (row "This browser doesn't say how it keeps the library.")
      persisted?       (row "This browser keeps the library until you clear the site's data.")
      :else            (row "This browser may clear the library when the device runs low on space."
                            (setting/button "keeping-the-library" [:storage/persist]
                                            "Ask the browser to keep it")))))

(defn this-browser
  "How this browser keeps the library, from the :storage in `state`, and
  the button that clears the cache."
  [{{:keys [usage] :as storage} :storage :as state}]
  (setting/group
   :this-browser "This browser"
   [:p "Unlike the rest, this belongs to this browser alone."]
   (when-let [unsaved (saves-ui/status-text state)]
     [:p unsaved])
   (setting/rows
    (keeping storage)
    (when usage
      (setting/fact "Space used" (text/megabytes usage)))
    (setting/action "searches-and-shows" "Searches and shows"
                    (str "Searches stay for a month, and the shows you opened and "
                         "those they recommend for a week, so that they show at once.")
                    [controls-ui/button {:icon             icons/trash
                                         :aria-describedby (setting/hint-id "searches-and-shows")
                                         :on               {:click [[:cache/clear]]}}
                     "Clear" [:span.visually-hidden " the searches and shows"]]))
   (status state :this-browser)))

;; The groups keep to their columns rather than flow between them, so that
;; none jumps to the other column when something in one changes its height.
;; How the app looks and plays is on the left, and where shows come from
;; and where they're kept on the right.
(defn content
  "The content of the Settings page for `state`, below its heading."
  [state]
  [:div.columns
   [:div
    (appearance state)
    (playback state)
    (recommendations state)]
   [:div
    (search-directories state)
    (special state)
    (subscriptions state)
    (syncing state)
    (this-browser state)]])
