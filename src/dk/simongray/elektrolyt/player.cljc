(ns dk.simongray.elektrolyt.player
  "The player that stays as the pages change: what it plays or shows from
  another tab or another of the listener's devices, and when it reports
  its position to the library.

  The player is a map of:

  - :id, the episode, as [feed-guid item-guid]
  - :media, the parts of the audio element's media state that the page
    reads, to the whole second
  - :seeking, the seconds that the seek bar is dragged to, while it's
    dragged
  - :volume, the level of the volume slider, and :volume-locked?, whether
    the device locks the volume, e.g. on an iPhone
  - :answer, the browser's last refusal to play, e.g. {:refused
    :not-allowed}
  - :buffering?, whether it has waited for data for half a second
  - :started, the time in milliseconds at which its element began to play
  - :elsewhere, the last media state from the tab or device that plays,
    and :now, the time in milliseconds of the clock that moves its
    position on"
  (:require #?(:clj [clojure.edn :as edn] :cljs [cljs.reader :as edn])
            [clojure.string :as str]
            [dk.simongray.play-nice.page.tabs.playback :as playback]
            [dk.simongray.podcast.app.library :as library]
            [dk.simongray.podcast.format.chapters :as chapters]
            [dk.simongray.podcast.profile :as profile]
            [dk.simongray.podcast.util.time :as time]
            [dk.simongray.elektrolyt.ui.artwork :as artwork]
            [dk.simongray.elektrolyt.ui.memo :as memo]
            [dk.simongray.wary-fetch.proxy :as proxy]
            [dk.simongray.wary-fetch.url :as url]))

(def element-name
  "The name of the lock that lets one tab's player play at a time."
  "dk.simongray.elektrolyt.player")

(def channel-name
  "The name of the BroadcastChannel on which the playing tab posts its
  media state and the other tabs send their commands."
  "dk.simongray.elektrolyt.player")

;; Up to 2×, like Apple Podcasts and YouTube, since faster speech is hard
;; to follow, and in quarter steps, since those who speed up tend to go
;; a little above 1× rather than straight to 1.5×.
;; https://marco.org/2013/10/18/podcast-app-playback-speeds
(def speeds
  "The speeds that the player offers, in quarter steps from 0.5× to 2×."
  [0.5 0.75 1 1.25 1.5 1.75 2])

(defn speed-options
  "The speeds that the player offers, each with its label, e.g. 1.5×, with
  the listener's `current` one among them, e.g. one that another app set."
  [current]
  (for [s (sort (distinct (cond-> speeds (and (number? current) (pos? current)) (conj current))))]
    [s (str s "×")]))

;; The profile can count a gap of more than 30 seconds between two reports
;; as a pause, and each report writes the library, so the player reports
;; at half that gap rather than every few seconds
(def report-seconds
  "How many seconds of playing pass between two reports of the position to
  the library."
  15)

;; One tab writes the position at a time. The play lock lets one element
;; play and pauses the one it takes over from, so a tab reports on its own
;; only while its element plays or as it pauses. A paused tab would report
;; the position it loaded, and its newer stamp would replace the playing
;; tab's position and count time that nobody heard as listened. The
;; episode ends at its outro only when a report reaches it, so reaching
;; the outro is a moment of its own.
(defn report?
  "Whether the player reports its position as the media state goes from
  `old` to `new` at `now`, given its `last` report, both in milliseconds,
  and the start of the `outro` in seconds, if any.

  It reports at a pause and, while the element plays, after a seek, on
  reaching the outro and every report-seconds, or at once when the clock
  went back past the last report."
  [old {:keys [paused seeking current-time] :as new} last now outro]
  (let [since (- now (or last 0))]
    (boolean
     (and (number? current-time)
          (or (and paused (false? (:paused old)))
              (and (not paused)
                   (or (and (:seeking old) (not seeking))
                       (and (number? outro)
                            (number? (:current-time old))
                            (< (:current-time old) outro)
                            (<= outro current-time))
                       (neg? since)
                       (>= since (* 1000 report-seconds)))))))))

(def told-keys
  "The keys of an element's media state that the playing tab posts to the
  other tabs."
  [:paused :ended :current-time :duration :playback-rate :volume :muted :status])

;; When two devices play, the one that began last plays on
;; (playback/newest). The other device's clock can be ahead of this one's.
(defn start
  "The time in milliseconds that counts as the start when the `player`
  begins to play at `now`. That's now, or just after the start of the
  playback that it takes over, e.g. from a device whose clock is ahead."
  [{:keys [elsewhere] :as player} now]
  (max now (inc (:started elsewhere 0))))

;; HTML leaves an element that failed unpaused, e.g. at a dead file or a
;; network failure, but it doesn't play
(defn told
  "The media state that the tab `tab` posts to the others at `now`, from
  its element's `media` state and its `player`.

  It holds the told-keys of the media state, the player's :id and
  :started, the tab, and now in milliseconds as both :at and :changed. An
  element that failed counts as paused."
  [media {:keys [id started] :as player} tab now]
  (cond-> (assoc (select-keys media told-keys) :id id :tab tab :at now :changed now)
    started        (assoc :started started)
    (:error media) (assoc :paused true)))

(def document-extension
  "The extension of the document in which a device tells the listener's
  other devices what it plays. The document sits among those of a sync,
  and a sync skips it because of the extension."
  ".playing")

(defn document-name
  "The name of the document in which the `device` tells the listener's
  other devices what it plays."
  [device]
  (str device document-extension))

(defn document
  "The body of the document that holds the media state `told` for the
  listener's other devices, which read it every `seconds` while it plays."
  [told seconds]
  (pr-str (assoc told :heartbeat-ms (* 1000 seconds))))

(defn from-document
  "The media state that another device wrote in the `body` of the document
  `name`, with the device as :device, or nil for anything else, e.g. one
  of a sync's documents."
  [name body]
  (when (and (string? body) (str/ends-with? name document-extension))
    (let [state (try (edn/read-string body)
                     (catch #?(:clj Exception :cljs :default) _ nil))]
      (when (and (map? state) (vector? (:id state)) (number? (:at state)))
        (assoc state :device (subs name 0 (- (count name) (count document-extension))))))))

;; A device's document stays as it was when the device stopped, e.g.
;; yesterday, and the profile is the better record of where the listener
;; left off. So a device that stopped counts only when it's the one that
;; played.
(defn heard
  "The newer at `now` of the media state `kept` from elsewhere and the one
  just `told`. That's the told one, unless the kept one is from a
  different tab and counts as newer, e.g. one that plays while the told
  one paused because its tab lost the play lock. The kept one also stays
  when the told one is from another device that doesn't play."
  [kept told now]
  (let [other? (not= (:tab kept) (:tab told))]
    (if (and other?
             (or (and kept (= (:tab kept) (:tab (playback/newest [told kept] now))))
                 (and (:device told) (:paused (playback/newest [told] now)))))
      kept
      told)))

(defn elsewhere
  "The media state of the other tab or device in the `player` while it
  still plays at the player's :now, or else nil, e.g. once it falls
  silent. It's nil while this tab's element plays too, since the tab it
  took the play lock from may still post its last state."
  [{:keys [elsewhere media now] :as player}]
  (when-not (false? (:paused media))
    (let [there (some-> elsewhere vector (playback/newest now))]
      (when (false? (:paused there))
        there))))

;; This tab's commands reach another tab at once, over the player's
;; channel. They'd reach another device only when it next reads this
;; device's document, seconds later, so this tab sends a device none.
(defn another-device
  "The media state of another of the listener's devices in the `player`
  while that device plays, or else nil."
  [player]
  (let [there (elsewhere player)]
    (when (:device there)
      there)))

(defn shown-id
  "The id of the episode that the `player` shows: the one that plays
  elsewhere, or else its own."
  [player]
  (:id (or (elsewhere player) player)))

(defn shown-media
  "The media state that the `player` shows: the one from elsewhere while
  that plays, moved on to the player's :now and to the whole second, or
  else this tab's element's. While another device plays, the volume is
  still this device's own."
  [{:keys [media now] :as player}]
  (if-let [there (elsewhere player)]
    (cond-> (assoc (select-keys there told-keys)
                   :current-time (some-> (playback/position there now) Math/floor))
      (:device there) (merge (select-keys media [:volume :muted])))
    media))

;; Every Play or Pause button uses this, so that a page's button, the
;; player's and its status line agree while another tab plays. An element
;; that failed doesn't play, though HTML leaves it unpaused. An episode
;; that another device plays gets a Play button that takes it over.
(defn playing
  "Where the `player` has the episode `id` playing: :here, :elsewhere in
  another tab, or nil."
  [{:keys [media] :as player} id]
  (when (some? id)
    (let [there (elsewhere player)]
      (cond
        (and (= id (:id there)) (not (:device there)))
        :elsewhere

        (and (= id (:id player)) (false? (:paused media)) (not (:error media)))
        :here))))

(defn here
  "The id of the episode that the element of the `player` plays, or nil."
  [{:keys [id] :as player}]
  (when (= :here (playing player id))
    id))

(defn taken-over?
  "Whether the playback `there`, in another tab or on another device,
  takes over from the `player` at `now`. It does when the player's
  element plays and the playback there began later."
  [{:keys [started] :as player} there now]
  (boolean (and (here player)
                (not= ::here (:tab (playback/newest [{:tab ::here :paused false :at now :started started}
                                                     there]
                                                    now))))))

(defn began?
  "Whether this tab's element began to play an episode as its player went
  from `old` to `new`."
  [old new]
  (boolean (and (here new) (not= (here old) (here new)))))

(defn told-anew?
  "Whether this tab tells the listener's other devices of its playback at
  once as its player goes from `old` to `new`.

  It does when its element begins to play an episode or stops and, while
  it plays, when its rate changes or a seek ends. Otherwise it tells them
  every few seconds."
  [old new]
  (let [rate     (comp :playback-rate :media)
        seeking? (comp :seeking :media)]
    (boolean (or (not= (here old) (here new))
                 (and (here new)
                      (or (not= (rate old) (rate new))
                          (and (seeking? old) (not (seeking? new)))))))))

(defn waiting?
  "Whether the `player` plays the episode `id` in this tab and has waited
  half a second or more for its data."
  [{:keys [buffering?] :as player} id]
  (boolean (and buffering? (= :here (playing player id)))))

(defn steady?
  "Whether the `player` plays its episode in this tab with the data to go
  on, e.g. so that a read of the episode's other files doesn't hold up its
  start."
  [{:keys [id buffering?] :as player}]
  (boolean (and id (not buffering?) (= :here (playing player id)))))

(defn content-facts
  "What the views of the main content may read of the `player`, which
  playing, shown-id and waiting? give: its episode and the one that it
  shows, whether it's paused, failed or waits for data, and the episode
  that plays elsewhere, with its device. They leave out the clock."
  [{:keys [media buffering?] :as player}]
  [(:id player) (shown-id player) (:paused media) (boolean (:error media)) (boolean buffering?)
   ((juxt :id :device) (elsewhere player))])

(defn clock-only?
  "Whether the state `new` differs from `old` in the player's clock alone:
  the position of the episode that it shows, here or in another tab, and
  the time that moves that on."
  [old new]
  (let [p        (:player old)
        q        (:player new)
        timeless #(dissoc % :current-time)]
    (and (every? #(or (= :player %) (identical? (get old %) (get new %)))
                 (into (set (keys old)) (keys new)))
         (= (dissoc p :media :now :elsewhere) (dissoc q :media :now :elsewhere))
         (= (content-facts p) (content-facts q))
         (= (timeless (shown-media p)) (timeless (shown-media q))))))

(def shown-keys
  "The keys of an element's media state that the page reads: the told-keys,
  and whether it seeks or failed."
  (conj told-keys :seeking :error))

;; HTML, time marches on: the element fires timeupdate every 15 to 250 ms
;; while it plays, and its played ranges grow with the position. Nothing
;; reads them, nor the buffered ranges or the ready and network states,
;; which change as the file loads.
;; https://html.spec.whatwg.org/multipage/media.html#time-marches-on
(defn whole-seconds
  "The shown-keys of the `media` state, with its position to the whole
  second, so that the page renders once a second while it plays rather
  than at every timeupdate."
  [media]
  (-> (select-keys media shown-keys)
      (update :current-time #(when (number? %) (Math/floor %)))))

(defn proxied
  "The `url` through the app's proxy, e.g. for a chapter's image, so that
  its site can't see who looks at the page. A data URL needs no fetch, so
  it stays as it is. For any other URL that isn't http or https, it
  returns nil."
  [url]
  (cond
    (url/web-url? url)          (:url (proxy/proxied "/proxy" {:url url}))
    (= "data" (url/scheme url)) url))

;; Podcasting 2.0 JSON chapters: what a chapters file links to can track
;; the listener
;; https://github.com/Podcastindex-org/podcast-namespace/blob/main/docs/examples/chapters/jsonChapters.md
(defn with-proxied-chapters
  "The Media Session `metadata` with its chapters' artwork through the
  app's proxy."
  [metadata]
  (update metadata :chapter-info
          (fn [chapters]
            (mapv (fn [chapter]
                    (update chapter :artwork #(mapv (fn [image] (update image :src proxied)) %)))
                  chapters))))

;; Media Session, MediaMetadata's artwork: the platform picks the size that
;; fits. Most feeds name a single artwork of 3000 pixels, which the lock
;; screen would fetch whole at each Play, from the artwork's own host,
;; while the episode's first bytes load.
;; https://w3c.github.io/mediasession/#dom-mediametadata-artwork
(def lock-screen-widths
  "The widths of the server's thumbnails that the lock screen gets."
  [256 512])

(defn with-thumbnail-artwork
  "The Media Session `metadata` with each artwork at an http or https URL
  as the server's thumbnails of it, which are square."
  [metadata]
  (cond-> metadata
    (:artwork metadata)
    (update :artwork
            (fn [images]
              (into []
                    (mapcat (fn [{:keys [src] :as image}]
                              (if (url/web-url? src)
                                (for [width lock-screen-widths]
                                  {:src   (artwork/thumbnail-url artwork/thumbnails-path src width)
                                   :sizes (str width "x" width)})
                                [image])))
                    images)))))

(defn playback-opts
  "The options that library/playback takes for the episode `id` in
  `state`: what's been read of its files, e.g. a chapters file, or nil."
  [{:keys [episodes] :as state} id]
  {:read (get-in episodes [id :result])})

(defn playback
  "The playback of the episode `id` in `state`, with what's been read of
  its files, e.g. a chapters file, its artwork as the server's thumbnails
  and its chapters' artwork through the app's proxy, or nil."
  [{:keys [library] :as state} id]
  (when (and library id)
    (some-> (library/playback library id (playback-opts state id))
            (update :metadata (comp with-proxied-chapters with-thumbnail-artwork)))))

;; A start at the end or past it, e.g. from a link's t, would only end the
;; episode and mark it played
(defn start-time
  "The seconds `t` to start an episode of `duration` seconds at, or nil
  when it's at or past the duration, if that's known."
  [duration t]
  (when-not (and (number? t) (number? duration) (<= duration t))
    t))

(defn moved-on?
  "Whether the `effects` of a library step stop the episode that played or
  play another."
  [effects]
  (boolean (some (comp #{:stop :play} first) effects)))

(def shown-playback
  "The playback of the episode that the player in a state shows. It's made
  again only when the episode, what's read of its files, or the library's
  feeds or profile change, since the page renders every second while it
  plays."
  (memo/remember-last
   (fn [state]
     (playback state (shown-id (:player state))))
   (fn [{:keys [library episodes player] :as state}]
     (let [id (shown-id player)]
       (into [(:feeds library) (:profile library) (get-in episodes [id :result])] id)))))

(defn chapter-doc
  "The chapters document of the `playback`, or nil."
  [playback]
  (:document (:chapters playback)))

(defn chapter-at
  "The chapter of the `playback` at `seconds`, or nil."
  [playback seconds]
  (when-let [doc (chapter-doc playback)]
    (when (number? seconds)
      (chapters/at doc seconds))))

(defn skips
  "The seconds to skip back and forward, as a pair, by the listener's
  preferences in `profile`."
  [profile]
  ((juxt :skip-back :skip-forward) (profile/preferences profile)))

(defn with-duration
  "The `media` state with the duration of the `playback` until the element
  has its own, e.g. after a reload, before it loads its metadata."
  [media playback]
  (cond-> media
    (and (not (number? (:duration media))) (number? (:duration playback)))
    (assoc :duration (:duration playback))))

(defn remaining
  "The seconds left in the `media` state, or nil while the duration is
  unknown."
  [{:keys [current-time duration]}]
  (when (and (time/finite? duration) (number? current-time))
    (max 0 (- duration current-time))))

;; Apache closes an idle connection after 5 s by default and nginx after
;; 75 s, so the next episode's connections are opened shortly before the
;; end, though one of a host's tracking prefixes may close its own sooner
;; https://httpd.apache.org/docs/2.4/mod/core.html#keepalivetimeout
;; https://nginx.org/en/docs/http/ngx_http_core_module.html#keepalive_timeout
(def warm-seconds
  "How many seconds before the end of an episode, or the start of its
  outro, the player opens the connections to the next episode's file."
  10)

(defn warm?
  "Whether the player opens the connections to the next episode's file at
  the `media` state: while it plays within warm-seconds of the end, or of
  the start of the `outro` in seconds, if any."
  [{:keys [paused current-time] :as media} outro]
  (let [end  (remaining media)
        left (if (and end (number? outro) (number? current-time))
               (min end (- outro current-time))
               end)]
    (boolean (and (false? paused) left (< left warm-seconds)))))

(defn warm-url
  "The URL of the file that the `playback` loads, when it's on the web
  rather than on the device, or nil."
  [{:keys [src local?]}]
  (when (and (not local?) (url/web-url? src))
    src))

;; W3C Remote Playback API: while the media plays elsewhere, the player
;; shows where
;; https://www.w3.org/TR/remote-playback/
(defn place-name
  "The name of the place where the episode of the `player` plays: the
  `name` of the device, or \"another device\" for one without a name. It's
  nil unless another of the listener's devices plays the episode."
  [player name]
  (when (another-device player)
    (or name "another device")))

(defn place-text
  "The text that says where the episode of the `player` plays, e.g.
  \"Playing on iPhone\" for a device of that `name`, or nil unless another
  of the listener's devices plays it."
  [player name]
  (some->> (place-name player name) (str "Playing on ")))

(defn status-text
  "The text of the status line of the `player`: the `place` from
  place-text, if any, or else that another tab plays, why it doesn't play
  or that it waits for data, or nil."
  [{:keys [media answer buffering?] :as player} place]
  (cond
    place
    (str place ".")

    (= :elsewhere (playing player (shown-id player)))
    "Playing in another tab."

    (:error media)
    ;; HTML, §4.8.11.5: a dead file and a format that the browser can't
    ;; play both end in MEDIA_ERR_SRC_NOT_SUPPORTED
    "This episode couldn't be played. The server or the network failed, or the browser can't play its format."

    (= :not-allowed (:refused answer))
    "Press Play to start."

    (= :not-supported (:refused answer))
    "This episode couldn't be played. The browser can't play its format."

    buffering?
    "Loading…"))

(defn entry
  "The entry of the episode `id` in the profile of the library `lib`, with
  its :position and :played?, or nil."
  [lib id]
  (when (and lib id)
    (profile/episode-entry (:profile lib) id)))
