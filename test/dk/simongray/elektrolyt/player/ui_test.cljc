(ns dk.simongray.elektrolyt.player.ui-test
  (:require [clojure.test :refer [deftest is testing]]
            [dk.simongray.podcast.app.library :as library]
            [dk.simongray.elektrolyt.library.queue-test :as queue-test]
            [dk.simongray.elektrolyt.player :as player]
            [dk.simongray.elektrolyt.player-test :refer [id lib playing-on-a-phone state]]
            [dk.simongray.elektrolyt.player.ui :as player-ui]
            [dk.simongray.elektrolyt.ui.controls :as controls]
            [dk.simongray.elektrolyt.ui.icons :as icons]
            [dk.simongray.elektrolyt.ui.lists :as lists-ui]
            [dk.simongray.elektrolyt.ui.stack :as stack]
            [dk.simongray.elektrolyt.ui-test :refer [elements nodes text-of]]))

(defn buttons
  "The buttons of the Hiccup `x`, with or without a class, and the buttons
  of ui.controls' aliases."
  [x]
  (filter #(and (vector? %) (keyword? (first %)) (re-find #"^(icon-)?button\b" (name (first %))))
          (nodes x)))

(defn attributes-of
  "The attributes of the element with the `id` in the Hiccup `x`."
  [id x]
  (some #(when (= id (:id (second %))) (second %))
        (filter #(map? (second %)) (concat (elements :input x) (elements :select x) (elements :div x)))))

(deftest the-main-action
  (is (= [[controls/icon-button icons/play "Play"] [controls/icon-button icons/pause "Pause"]]
         (map (comp (juxt first (comp :icon second) last) player-ui/play-button)
              [{:id [:feed "ep"] :media {:paused true}} {:id [:feed "ep"] :media {:paused false}}]))
      "Play and Pause, as their icons alone, named by their words")
  (is (= [false true]
         (map (comp :data-waiting second player-ui/play-button)
              [{:id [:feed "ep"] :media {:paused false}}
               {:id [:feed "ep"] :media {:paused false} :buffering? true}]))
      "marked while the episode waits for data"))

(deftest nothing-playing
  (is (nil? (player-ui/region {:library (library/make "test")}))
      "no player, so that the main content has the room"))

(deftest an-episode-that-plays
  (let [x (player-ui/region (state {}))]
    (is (re-find #"Episode 7" (text-of (elements :div.player-title x))))
    (is (re-find #"News" (text-of (elements :div.player-title x))) "with its chapter")
    (is (= [(lists-ui/episode-href lib id "Episode 7") (lists-ui/show-href lib (first id) "A Show")]
           (map (comp :href second) (elements :a (elements :div.player-title x))))
        "the episode's title and the show's name, links to their pages")
    (is (= ["Episode 7" "A Show" "News"]
           (keep (comp :title second) (concat (elements :a (elements :div.player-title x))
                                              (elements :span (elements :div.player-title x)))))
        "each with its whole text as its tooltip, where the line cuts it short")
    (is (= ["Back 15 seconds" "Pause" "Forward 30 seconds" "Mute" "Previous chapter" "Next chapter"]
           (map text-of (buttons x)))
        "Play between back and forward and the speaker after them, then the chapters' buttons, every one in view")
    (testing "the seek bar, which a screen reader reads in words"
      (is (= {:min 0 :max 3600 :step 1 :value 75 :aria-valuetext "1 minute, 15 seconds, News"}
             (select-keys (attributes-of "player-position" x) [:min :max :step :value :aria-valuetext])))
      (is (= 600 (:value (attributes-of "player-position" (player-ui/region (state {:seeking 600})))))
          "where it's dragged to, while it is")
      (is (= [[:player/released]] (get-in (attributes-of "player-position" x) [:on :pointerup]))
          "until it's let go, though it ends where it began")
      (is (= {:--played (str (double (/ 75 3600)))}
             (:style (second (first (elements :div.player-bar x)))))
          "which draws how much has played")
      (is (= {:--clock "8ch"} (:style (second (first (elements :div.player-seek x)))))
          "with times as wide as the duration, 1:00:00, and its minus"))
    (testing "for e-paper, to the minute, so that a panel draws it again once a minute"
      (let [paper (player-ui/region (assoc (state {}) :paper? true))]
        (is (= 60 (:value (attributes-of "player-position" paper))))
        (is (= ["1m" "−59m"] (map text-of (elements :time (elements :div.player-seek paper)))))
        (is (= 600 (:value (attributes-of "player-position" (player-ui/region (assoc (state {:seeking 600}) :paper? true)))))
            "but where it's dragged to, while it is")))
    (is (= "1.5" (some #(when (:selected (second %)) (:value (second %))) (elements :option x)))
        "the speed that it plays at")
    (is (= "Speed" (:title (attributes-of "player-speed" x))) "named by its title, its tooltip")))

(deftest the-marks-of-chapters
  (let [chapters [{:start-time 0 :title "Intro"} {:start-time 60 :title "News"} {:start-time 3600 :title "After"}]
        x        (player-ui/chapter-marks {:duration 3600} chapters)]
    (is (= {:aria-hidden "true"} (second x)) "for a pointer alone")
    (is (= [{:title "News"
             :style {:--at (str (double (/ 60 3600)))}
             :on    {:click [[:player/press {:action :seekto :seek-time 60}]]}}]
           (map #(select-keys (second %) [:title :style :on]) (elements :span.player-chapter-mark x)))
        "where each chapter after the first begins in the episode, a press to its start")
    (is (nil? (player-ui/chapter-marks {} chapters)) "and none before the duration is known")
    (is (nil? (player-ui/chapter-marks {:duration ##Inf} chapters)) "nor for a stream without an end")))

(deftest an-episode-without-a-title
  (is (= [["Untitled episode" "Untitled episode"]]
         (map (juxt (comp :title second) last)
              (take 1 (elements :a (player-ui/now-playing {} 0 "/e" "/s" nil)))))
      "has a name for its link nonetheless"))

(deftest an-episode-that-another-device-plays
  (let [x (player-ui/region
           (-> (state {:media     {:paused true :current-time 30 :duration 3600 :playback-rate 1}
                       :elsewhere (assoc playing-on-a-phone :id id :duration 3600)
                       :now       12000})
               (assoc-in [:library :profile :devices "phone" :name] "Phone")))]
    (is (re-find #"^Playing on Phone" (text-of (last (elements :p (elements :div.player-title x)))))
        "says where at the start of the line under the title, so that it's never cut off")
    (is (= [[:span.player-device {:title "Phone"} [:span.visually-hidden "Playing on "] "Phone"]]
           (elements :span.player-device x))
        "as a badge with the device's name, whose first words only a screen reader reads")
    (is (= [:p.visually-hidden {:role "status"} "Playing on Phone."]
           (first (elements :p.visually-hidden x)))
        "and a screen reader hears it as it changes")
    (is (= 112 (:value (attributes-of "player-position" x))) "at the position that it has reached there")
    (is (= [["Back 15 seconds" "true"] ["Play here" nil] ["Forward 30 seconds" "true"] ["Mute" nil]
            ["Previous chapter" "true"] ["Next chapter" "true"]]
           (map (juxt text-of (comp :aria-disabled second)) (buttons x)))
        "with Play here, and the buttons that would act there disabled, since a device gets no commands")
    (is (= [[:player/play {:id id} nil]]
           (some #(when (= "Play here" (text-of %)) (get-in % [1 :on :click])) (buttons x)))
        "which takes the episode over")
    (is (= [true true] (map #(:disabled (attributes-of % x)) ["player-position" "player-speed"]))
        "and the seek bar and the speed only show their values there")))

(deftest what-plays-next
  (let [x    (player-ui/up-next (queue-test/state true 1 2 3 4))
        more #(let [[_ {:keys [href]} & texts] (first (elements :a.stack-more %))]
                [href (map text-of (apply concat texts))])]
    (is (= "Queue" (:title (second (first (elements :button.stack-button x)))))
        "a stack named Queue")
    (is (= ["Next: Episode 2, and 2 more"]
           (keep #(when (= "up-next-stack-description" (:id (second %))) (text-of %))
                 (elements :span.visually-hidden x)))
        "and described by what plays next")
    (is (= ["Play Episode 2" "Play Episode 3" "Play Episode 4"]
           (map text-of (elements :button.stack-item x)))
        "which fans them out")
    (is (= (conj (stack/closed "up-next-stack") [:player/play {:id (queue-test/id 2)} nil])
           (get-in (first (elements :button.stack-item x)) [1 :on :click]))
        "each played at a press, which closes the fan")
    (is (= [[:page/drag-row [:queue/move (queue-test/id 2)]]]
           (map #(take 2 (first (get-in % [1 :on :pointerdown])))
                (take 1 (elements :button (elements :span.menu x)))))
        "and moved in the queue by its grip")
    (is (= ["/queue" ["2 more in the queue" "1 more in the queue" "View Queue"]] (more x))
        "and then links to the queue, saying how many the window leaves out")
    (with-redefs [player-ui/stack-size 2]
      (is (= ["/queue" ["2 more in the queue" "1 more in the queue"]]
             (more (player-ui/up-next (queue-test/state true 1 2 3 4))))
          "though there are more than the fan can show"))
    (is (empty? (elements :a.stack-more (player-ui/up-next (assoc (queue-test/state true 1 2 3 4)
                                                                  :route {:name :route/queue}))))
        "except on the Queue page, which a press would only add to the history again"))
  (is (nil? (player-ui/up-next (queue-test/state true 1)))
      "and nothing after the last, since an empty queue has nothing to go to"))

(deftest the-colours-of-the-stack
  (let [own   (:artwork (player/shown-playback (state {})))
        state (assoc (state {}) :colors {own     {:seed "#000000"}
                                         "a.jpg" {:seed "#111111"}
                                         "b.jpg" {:seed "#111111"}
                                         "d.jpg" {:seed "#444444"}
                                         "e.jpg" {:seed "#555555"}})]
    (is (= {:--seed-1 "#111111" :--seed-2 "#000000" :--seed-3 "#444444" :--seed-4 "#555555"}
           (player-ui/corner-seeds state (for [artwork ["a.jpg" own "a.jpg" "b.jpg" "c.jpg" "d.jpg" "e.jpg"]]
                                           {:artwork artwork})))
        "for the corners of its square, the first four seeds up next that are known and differ from each other, the player's own among them")))

(deftest the-status-line
  (is (= [:p.visually-hidden {:role "status"} "Loading…"]
         (first (elements :p.visually-hidden (player-ui/region (state {:buffering? true})))))
      "which only a screen reader reads, so that the player doesn't move as it changes"))

(deftest the-volume
  (let [mute   #(some (fn [b] (when (#{"Mute" "Unmute"} (text-of b)) [(text-of b) (:on (second b))]))
                      (buttons %))
        slider #(select-keys (attributes-of "player-volume" %) [:value :aria-valuetext :on])]
    (let [x (player-ui/region (state {:volume 0.5}))]
      (is (= ["Mute" {:click [[:player/mute true]]}] (mute x)) "a speaker that mutes")
      (is (= {:value 0.5 :aria-valuetext "50%" :on {:input [[:player/volume [:event/target-number]]]}}
             (slider x))
          "and the slider that rises from it, whose level a screen reader reads"))
    (let [x (player-ui/region (state {:volume 0.5
                                      :media  {:paused false :current-time 75 :duration 3600 :muted true}}))]
      (is (= ["Unmute" {:click [[:player/mute false]]}] (mute x)))
      (is (= {:value 0 :aria-valuetext "0%" :on {:input [[:player/volume [:event/target-number]]
                                                         [:player/mute false]]}}
             (slider x))
          "at silence while muted, which moving it ends"))
    (let [x (player-ui/region (state {:volume 0.5 :volume-locked? true}))]
      (is (= "Mute" (first (mute x))))
      (is (empty? (slider x))
          "a mute button alone where the device locks the volume, rather than a slider at a false level")))
  (is (= [icons/speaker-slash icons/speaker-slash icons/speaker-low icons/speaker-high]
         (map #(apply player-ui/volume-icon %) [[1 true] [0 false] [0.3 false] [0.8 false]]))
      "the icon shows the level, struck out while muted or silent"))
