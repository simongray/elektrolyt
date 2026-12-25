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
  "What the Sync group says of the `last-sync`, as devices/last-sync has
  it: when this browser last synced, or that it couldn't."
  [{:keys [at failed?] :as last-sync}]
  (cond
    (nil? last-sync) "This browser hasn't synced yet."
    failed?          (list "This browser couldn't sync on " (date-time at)
                           ". It tries again by itself.")
    :else            (list "This browser last synced on " (date-time at) ".")))

;; A browser syncs one way at a time, like Joplin with its target and
;; AntennaPod with its provider, so one row names the way
;; https://joplinapp.org/help/apps/sync/
;; https://antennapod.org/documentation/general/synchronization
(defn way-row
  "The row of the `way` that this browser syncs, as devices/way has it."
  [{:keys [kind] :as way}]
  (case kind
    :server (setting/action "sync-way" "Through this server"
                            (str "Each browser that opens the app here is one of "
                                 "your devices. They sync through a folder that "
                                 "the server keeps."))))

(defn own-row
  "The row of this browser among the devices in `state`, with its name
  for the listener to change."
  [state]
  (let [id "device-name"]
    (setting/row id
                 [:label {:for id} "This browser"]
                 "The name that your other devices show for it."
                 [:input {:type             "text"
                          :id               id
                          :value            (or (devices/own-name state) "")
                          :autocomplete     "off"
                          :aria-describedby (setting/hint-id id)
                          :on               {:change [[:devices/rename [:event/target-value]]]}}])))

;; WhatsApp lists the linked devices with when each was last active, and
;; logs one out from the list or from the device itself. Here those are
;; Remove and Stop syncing.
;; https://faq.whatsapp.com/378279804439436
(defn device-row
  "The row of another of the listener's devices, as devices/others has it:
  its name, when it was last active, and the button that removes it."
  [{:keys [id name last-active behind?] :as device}]
  (let [row-id (str "device-" id)
        title  (or name "A browser without a name")]
    (setting/action row-id title
                    (list (when last-active
                            (list "Last active on " (date-time last-active) ". "))
                          (when behind?
                            "It hasn't caught up with this browser."))
                    [controls-ui/button {:icon             icons/x
                                         :aria-describedby (setting/hint-id row-id)
                                         :on               {:click [[:devices/remove id]]}}
                     "Remove" [:span.visually-hidden " " title]])))

;; Firefox's settings have the same pair: its sync runs by itself at
;; intervals, and a Sync now button runs one at once
;; https://support.mozilla.org/en-US/kb/how-do-i-set-sync-my-computer
;;
;; The rows share one container. With the devices in a list of their own
;; between two containers, Chrome 152 drew none of the first one's rows
;; once the list gained a row, until something else laid the page out.
(defn syncing
  "The sync of this browser with the listener's other devices in `state`:
  when it last synced, a button that syncs it now, the way that it syncs,
  the devices, and a button that stops it. A browser that has left has
  the button that syncs it again instead. It's nil where the browser has
  no way to sync."
  [state]
  (when-let [way (devices/way state)]
    (setting/group
     :sync "Sync"
     [:p "Your subscriptions, queue, play progress and most settings follow "
      "you to your other devices. A device that you remove stops syncing "
      "until you turn sync on again there."]
     (if (devices/left? state)
       (setting/rows
        (setting/action "sync-join" "This browser doesn't sync"
                        (str "You stopped it here, or removed this browser on "
                             "another device. Its library stays as it is.")
                        [:button {:type             "button"
                                  :aria-describedby (setting/hint-id "sync-join")
                                  :on               {:click [[:devices/join]]}}
                         "Sync again"]))
       (setting/rows
        (setting/action "sync-now" "Sync with your other devices"
                        (last-synced (devices/last-sync state))
                        [controls-ui/button {:icon             icons/arrows-clockwise
                                             :aria-describedby (setting/hint-id "sync-now")
                                             :on               {:click [[:library/sync]]}}
                         "Sync now"])
        (way-row way)
        (own-row state)
        (map device-row (devices/others state))
        (setting/action "sync-leave" "Stop syncing in this browser"
                        (str "Its library stays as it is, and your other "
                             "devices stop waiting for it.")
                        [:button {:type             "button"
                                  :aria-describedby (setting/hint-id "sync-leave")
                                  :on               {:click [[:devices/leave]]}}
                         "Stop syncing"])))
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
                            [:button {:type             "button"
                                      :aria-describedby (setting/hint-id "keeping-the-library")
                                      :on               {:click [[:storage/persist]]}}
                             "Ask the browser to keep it"]))))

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
