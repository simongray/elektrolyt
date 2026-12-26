(ns dk.simongray.elektrolyt.player.ui-scenes
  "Scenes of the player, from nothing playing to the ways an episode can
  fail to play."
  (:require [dk.simongray.podcast.app.library :as library]
            [dk.simongray.podcast.profile.queue :as profile.queue]
            [dk.simongray.elektrolyt.scenes :refer [artwork feed url]]
            [dk.simongray.elektrolyt.ui :as ui]
            [portfolio.replicant :refer [defscene]]))

(def lib
  "A library subscribed to the scenes' show, with its artwork."
  (library/subscribe (library/make "scenes") url (assoc feed :itunes/image {:href artwork})))

(def id
  "The id of the scenes' episode, which has chapters."
  [(first (keys (:feeds lib))) "PC20-273"])

(def episodes
  "What the app read of the episode's files: its chapters file."
  {id {:status :read
       :result {:chapters {:source   :file
                           :document {:chapters [{:start-time 0 :title "Show Open"}
                                                 {:start-time 81 :title "A sales meeting with the Christian broadcasters"}
                                                 {:start-time 666 :title "Show and tell: PodcastIndexRobot.com"}]}}}}})

(def media
  "The state of the audio element, 10 minutes and 30 seconds in."
  {:status        :ready
   :paused        false
   :current-time  630
   :duration      5385
   :playback-rate 1
   :volume        1
   :muted         false})

(defn playing
  "The state of the Queue page while the scenes' episode plays, with the
  `player` merged in."
  [player]
  {:route    {:name :route/queue}
   :library  lib
   :episodes episodes
   :player   (merge {:id     id
                     :media  media
                     :volume 1}
                    player)})

(defscene nothing-playing
  "Before the listener plays anything, when the page has no player."
  (ui/page {:route {:name :route/queue} :library (library/make "scenes")}))

(defscene an-episode-that-plays
  "The episode, its chapter and its controls, all in view at every width."
  (ui/page (playing {})))

(defscene paused-with-the-volume-locked
  "A paused episode on an iPhone, whose speaker only mutes, since only the
  device's buttons set the volume."
  (ui/page (playing {:media (assoc media :paused true) :volume-locked? true})))

(defscene while-it-waits-for-data
  "The player once it has waited half a second for data, which its status
  line tells a screen reader."
  (ui/page (playing {:media (assoc media :status :buffering) :buffering? true})))

(defscene a-file-that-wont-play
  "A file that the server or the network failed to give, or that the
  browser can't play."
  (ui/page (playing {:media (assoc media :paused true :status :error
                                   :error {:code :src-not-supported})})))

(defscene playing-in-another-tab
  "The playback of another tab, 15 minutes in, which this tab's player
  shows and controls, with its own element paused where it loaded."
  (ui/page (playing {:media     (assoc media :paused true)
                     :elsewhere (assoc media :id id :tab "other" :at 0 :changed 0
                                       :current-time 900)
                     :now       0})))

(defscene playing-on-another-device
  "The playback of another of the listener's devices, 15 minutes in, which
  this device's player shows, with Play here to take it over. A device
  gets no commands, so the other controls only show their state there."
  (ui/page (-> (playing {:media     (assoc media :paused true)
                         :elsewhere (assoc media :id id :tab "other" :device "phone" :at 0 :changed 0
                                           :current-time 900)
                         :now       0})
               (assoc-in [:library :profile :devices "phone" :name] "Safari on iPhone"))))

(defscene a-play-that-the-browser-refused
  "A play before the page may play, e.g. after a reload, which the
  listener's own press starts."
  (ui/page (playing {:media (assoc media :paused true) :answer {:refused :not-allowed}})))

(defscene with-episodes-up-next
  "The stack of the three episodes that play after this one, whose fan of
  them rises above it at a press."
  (ui/page (update (playing {}) :library
                   (fn [lib]
                     (reduce #(library/update-profile %1 profile.queue/enqueue [(first id) (str "PC20-" %2)])
                             lib
                             [273 275 274 272])))))

(defscene in-the-colours-of-its-artwork
  "The player in the colours of the artwork of what plays, once they're
  worked out, here of a deep red."
  (ui/page (assoc (playing {}) :colors {artwork {:seed "#9e2a2b" :dominant "#888888"}})))

(defscene on-e-paper
  "The player where this browser shows the app for e-paper: its clock in
  whole minutes, and no colour from the artwork. Choose E-paper in the
  toolbar's Background menu to see it on its white bar."
  (ui/page (assoc (playing {}) :paper? true
                  :colors {artwork {:seed "#9e2a2b" :dominant "#888888"}})))
