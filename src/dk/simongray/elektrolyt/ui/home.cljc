(ns dk.simongray.elektrolyt.ui.home
  "Home's sections: the start of the queue, picks like what the listener
  heard last, and About.

  Apple Podcasts, Pocket Casts and Overcast don't show the queue on their
  home pages, though Apple's widget shows Up Next. Apple Podcasts' Home
  has You Might Like, and so does Pocket Casts' Discover.
  https://support.apple.com/guide/iphone/find-podcasts-iph19bb8e705/ios
  https://support.pocketcasts.com/article/subscribing-to-podcasts/"
  (:require [dk.simongray.podcast.profile :as profile]
            [dk.simongray.elektrolyt.library.picks :as picks]
            [dk.simongray.elektrolyt.library.picks.ui :as picks-ui]
            [dk.simongray.elektrolyt.library.queue :as queue]
            [dk.simongray.elektrolyt.library.queue.ui :as queue-ui]
            [dk.simongray.elektrolyt.player :as player]
            [dk.simongray.elektrolyt.ui.lists :as lists-ui]
            [dk.simongray.elektrolyt.ui.time :as time-ui]))

(def queue-count
  "How many episodes from the start of the queue Home shows, as many as
  the picks beside them."
  (get-in picks/places [:home :limit]))

(defn up-next
  "The section with the start of the queue in `state` and a link to the
  Queue page, or the text of an empty queue. The first episode is marked
  while the player has it: Now playing while it plays, in this tab, in
  another or on another device, and else Paused."
  [{:keys [library player] :as state}]
  (let [episodes (:episodes (queue/view library))
        playing  (:id (queue/current state))
        mark     (if (or (player/playing player playing) (player/another-device player))
                   "Now playing"
                   "Paused")]
    [:section {:aria-labelledby "home-queue"}
     [:h2#home-queue {:tabindex -1} "Up next"]
     (if (empty? episodes)
       (queue-ui/empty-queue state)
       (list
        [:ol.queue {:role "list"}
         (for [{:keys [id] :as episode} (take queue-count episodes)]
           [:li {:replicant/key (pr-str id)}
            [:article.queue-episode
             (queue-ui/row state episode (when (= playing id) [mark]))]])]
        (lists-ui/more :route/queue "The whole queue" (queue-ui/summary episodes))))]))

(def picks-section
  "Home's section of picks: the id and text of its heading, the start of
  its line of why, and its text when there are none."
  {:id      "home-picks"
   :heading "You might like"
   :lead    "Like what you heard last, about"
   :none    "Episodes like the ones you listen to will show here."})

;; A page keeps the build that it started with until it's loaded again, so
;; two of the listener's devices can run different ones
(defn build-line
  "What About says of the `build` that the page runs, a map of its :time
  and the :commit that it was built from, if known, e.g. \"Build 46d787f
  of 27 Dec 2026 at 11:04.\" A page without a build is one in development."
  [{:keys [commit time] :as build}]
  (if build
    [:p
     (if commit
       (str "Build " (subs commit 0 (min 7 (count commit))) " of ")
       "Built on ")
     [:time {:datetime (time-ui/date-attribute time)}
      (time-ui/date-text time) " at " (time-ui/time-text time)]
     "."]
    [:p "A development build."]))

(defn about
  "The section about the app, whose text is still to be written, with the
  `build` that the page runs."
  [build]
  [:section {:aria-labelledby "about"}
   [:h2#about {:tabindex -1} "About"]
   [:p "To be written."]
   (build-line build)])

(defn content
  "The content of Home in `state`: the queue, the picks and then About, or
  About first for a listener with no shows yet.

  In two columns, About goes under the shorter of the two lists, which is
  the picks beside a queue and the queue's text when it's empty
  (layout.css)."
  [{:keys [library build] :as state}]
  (let [app (about build)]
    (if-not library
      app
      (let [queue (up-next state)
            picks (picks-ui/kept-section state picks-section (picks/kept state [:home]))]
        (cond
          ;; the subscriptions alone, since the Library page's shows count
          ;; every episode, and the profile changes at each position report
          (empty? (some-> library :profile profile/subscriptions))
          (list app [:div.columns queue picks])

          (empty? (:episodes (queue/view library)))
          [:div.columns.first-short queue picks app]

          :else
          [:div.columns queue picks app])))))
