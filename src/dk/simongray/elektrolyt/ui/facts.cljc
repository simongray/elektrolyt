(ns dk.simongray.elektrolyt.ui.facts
  "The facts of an episode or a show in a line, e.g. its show, date and
  length."
  (:require [clojure.string :as str]
            [dk.simongray.elektrolyt.ui.controls :as controls]
            [dk.simongray.elektrolyt.ui.icons :as icons]
            [dk.simongray.elektrolyt.ui.time :as time-ui]
            [dk.simongray.wary-fetch.url :as url]))

(defn started?
  "Whether an episode's `entry` in the profile is started and not yet
  played."
  [{:keys [position played?]}]
  (and (number? position) (pos? position) (not played?)))

;; The time left is among the episode's facts, like in the rows of the
;; queue and the inbox, rather than in Resume, which it made wide
(defn time-left
  "How long an episode of `duration` seconds lasts, or has left once its
  `entry` in the profile is started, e.g. 50m left, or nil when the
  duration is unknown."
  [duration {:keys [position] :as entry}]
  (when (number? duration)
    (if (started? entry)
      (conj (time-ui/duration (max 0 (- duration position))) " left")
      (time-ui/duration duration))))

(defn source-host
  "The domain of the feed `supplement` that an episode came from, without
  www., or nil when it isn't a URL."
  [supplement]
  (when (string? supplement)
    (some-> (url/host supplement) (str/replace #"^www\." "") not-empty)))

(defn source-text
  "The words that say an episode came from the feed `supplement` rather
  than its show's own, e.g. \"From drpodcast.nu\", or nil when it didn't."
  [supplement]
  (when supplement
    (str "From " (or (source-host supplement) "another feed"))))

;; Apple Podcasts keeps subscriber-only episodes on the show's one page and
;; marks them in their rows rather than listing them apart. The mark here
;; is a puzzle piece, for an episode that fills a gap in its show's own
;; feed.
;; https://podcasters.apple.com/support/set-up-your-show-for-a-subscription
(defn source
  "The mark for the row of an episode that came from the feed `supplement`:
  a puzzle piece whose tooltip and hidden text say where from, or nil."
  [supplement]
  (when-let [text (source-text supplement)]
    [:span
     (controls/in-text icons/puzzle-piece text)
     [:span.visually-hidden text]]))

(defn labelled-source
  "The mark for the page of an episode that came from the feed
  `supplement`: a puzzle piece and the words that say where from, or nil."
  [supplement]
  (when-let [text (source-text supplement)]
    [:span.source (controls/in-text icons/puzzle-piece) text]))

(def comma
  "What a screen reader gets between two facts, so that it doesn't run them
  together."
  [:span.visually-hidden ", "])

(def separator
  "What stands between two facts in text that stays on one line: a middle
  dot that shows, and a comma for a screen reader."
  (list [:span.separator {:aria-hidden "true"} " · "] comma))

;; A dot in the text ended one line or started the next where the line
;; wrapped, so the layout draws the dots instead (layout.css)
(defn line
  "The `facts` in a line that wraps between them, with a middle dot between
  two on the same line, e.g. Technology · Explicit, or nil when none of
  them has a value."
  [facts]
  (when-let [facts (seq (remove nil? facts))]
    (into [:p.facts] (interpose comma (for [fact facts] [:span.fact fact])))))
