(ns dk.simongray.elektrolyt.player-test
  (:require [clojure.test :refer [deftest is]]
            [dk.simongray.podcast.app.library :as library]
            [dk.simongray.elektrolyt.player :as player]))

(def feed
  "A feed of an episode of an hour, in the show's artwork."
  {:rss/title    "A Show"
   :itunes/image {:href "https://example.org/a.jpg"}
   :rss/items    [{:rss/title       "Episode 7"
                   :rss/guid        {:content "e7"}
                   :rss/enclosure   {:url "https://example.org/7.mp3" :type "audio/mpeg"}
                   :itunes/duration 3600}]})

(def lib
  (library/subscribe (library/make "test") "https://example.org/feed.xml" feed))

(deftest the-speeds-on-offer
  (is (= ["0.5×" "0.75×" "1×" "1.25×" "1.5×" "1.75×" "2×"] (map second (player/speed-options 1)))
      "in quarter steps up to 2×")
  (is (= [1.75 2 2.5] (take-last 3 (map first (player/speed-options 2.5))))
      "and a faster speed that the listener has already, e.g. from another app"))

(def id
  [(first (keys (:feeds lib))) "e7"])

(def episodes
  "What the app read of the files of the episode: its chapters."
  {id {:status :read
       :result {:chapters {:document {:chapters [{:start-time 0 :title "Intro"}
                                                 {:start-time 60 :title "News"}]}}}}})

(defn state
  "The state of a page whose player has the episode, 75 seconds in as it
  plays, with the `player` merged in."
  [player]
  {:library  lib
   :episodes episodes
   :player   (merge {:id    id
                     :media {:paused false :current-time 75 :duration 3600 :playback-rate 1.5}}
                    player)})

(deftest when-the-library-hears-of-it
  (let [playing {:paused false :current-time 100}
        now     1000000
        last    (- now 3000)]
    (is (player/report? playing {:paused true :current-time 101} last now nil) "at a pause")
    (is (player/report? {:paused false :seeking true} {:paused false :seeking false :current-time 600} last now nil)
        "after a seek")
    (is (player/report? {:paused false :current-time 1739} {:paused false :current-time 1740} last now 1740)
        "as it reaches the outro")
    (is (not (player/report? {:paused false :current-time 1741} {:paused false :current-time 1742} last now 1740))
        "but not again in it")
    (is (player/report? playing {:paused false :current-time 101} (- now 15000) now nil) "every fifteen seconds")
    (is (player/report? playing {:paused false :current-time 101} nil now nil) "and as it starts")
    (is (not (player/report? playing {:paused false :current-time 103} last now nil)) "but not sooner")
    (is (player/report? playing {:paused false :current-time 103} (+ now 60000) now nil)
        "unless the clock went back past the last report")
    (is (not (player/report? {:paused true} {:paused true :current-time 100} nil now nil)) "nor while paused")
    (is (not (player/report? {:paused true :seeking true} {:paused true :seeking false :current-time 600} nil now nil))
        "nor after the seek of a paused element, e.g. as it loads an episode that another tab plays")))

(deftest when-the-next-file-is-warmed
  (is (not (player/warm? {:paused false :current-time 3580 :duration 3600} nil))
      "not 20 s before the end")
  (is (player/warm? {:paused false :current-time 3595 :duration 3600} nil) "but 5 s before it")
  (is (not (player/warm? {:paused true :current-time 3595 :duration 3600} nil)) "while it plays")
  (is (player/warm? {:paused false :current-time 3000 :duration 3600} 3005)
      "or 5 s before the outro")
  (is (not (player/warm? {:paused false :current-time 3595 :duration ##Inf} nil))
      "and not without a duration, e.g. of a live stream")
  (is (= "https://example.org/7.mp3"
         (player/warm-url (player/playback (state {}) id)))
      "an episode's file on the web")
  (is (nil? (player/warm-url {:src "blob:https://example.org/1" :local? true}))
      "but not one on the device"))

(deftest a-render-a-second
  (is (= {:current-time 12.0 :paused false :seeking false}
         (player/whole-seconds {:current-time 12.7 :paused false :seeking false :played [[0 12.7]]})))
  (is (= (player/whole-seconds {:current-time 12.1 :paused false :played [[0 12.1]] :buffered [[0 80.4]]
                                :seekable [[0 600]] :ready-state :have-current-data :network-state :loading})
         (player/whole-seconds {:current-time 12.4 :paused false :played [[0 12.4]] :buffered [[0 83.9]]
                                :seekable [[0 3600]] :ready-state :have-enough-data :network-state :idle}))
      "so two states a few hundred milliseconds apart are equal, however much of the file loaded")
  (is (= {:current-time nil} (player/whole-seconds {:current-time nil :played []}))))

(deftest the-images-of-chapters-through-the-proxy
  (is (= {:title        "E"
          :chapter-info [{:title "Intro" :start-time 0
                          :artwork [{:src "/proxy?url=https%3A%2F%2Fexample.org%2F1.jpg"}]}
                         {:title "Two" :start-time 60 :artwork []}
                         {:title "Three" :start-time 120 :artwork [{:src "data:image/png;base64,iVBORw0K"}]}]}
         (player/with-proxied-chapters
          {:title        "E"
           :chapter-info [{:title "Intro" :start-time 0 :artwork [{:src "https://example.org/1.jpg"}]}
                          {:title "Two" :start-time 60}
                          {:title "Three" :start-time 120 :artwork [{:src "data:image/png;base64,iVBORw0K"}]}]})))
  (is (= "data:image/jpeg;base64,/9j/" (player/proxied "data:image/jpeg;base64,/9j/"))
      "but not the image of an ID3 chapter, which the media file holds")
  (is (nil? (player/proxied "//example.org/1.jpg")) "nor a URL that isn't http or https")
  (is (nil? (player/proxied nil))))

(deftest the-artwork-of-the-lock-screen
  (is (= [{:src "/artwork?url=https%3A%2F%2Fexample.org%2Fa.jpg&w=256" :sizes "256x256"}
          {:src "/artwork?url=https%3A%2F%2Fexample.org%2Fa.jpg&w=512" :sizes "512x512"}]
         (:artwork (player/with-thumbnail-artwork {:artwork [{:src "https://example.org/a.jpg"}]})))
      "is the server's thumbnails, rather than an original of often 3000 pixels")
  (is (= [{:src "data:image/png;base64,iVBORw0K"}]
         (:artwork (player/with-thumbnail-artwork {:artwork [{:src "data:image/png;base64,iVBORw0K"}]})))
      "but for one in a data URL, which needs no fetch")
  (is (= {:title "E"} (player/with-thumbnail-artwork {:title "E"})) "and none for none"))

(deftest when-the-other-files-are-read
  (is (player/steady? {:id id :media {:paused false}}) "once the episode plays")
  (is (not (player/steady? {:id id :media {:paused false} :buffering? true}))
      "but not while it waits for data, e.g. as the file opens")
  (is (not (player/steady? {:id id :media {:paused true}})) "nor while it's paused")
  (is (not (player/steady? {:media {:paused false}})) "nor without an episode"))

(deftest the-chapter-at-a-time
  (let [pb {:chapters {:document {:chapters [{:start-time 0 :title "A"} {:start-time 60 :title "B"}]}}}]
    (is (= "B" (:title (player/chapter-at pb 75))))
    (is (nil? (player/chapter-at pb nil)))
    (is (nil? (player/chapter-at {} 75)) "none for an episode without chapters")))

(deftest the-duration-before-the-metadata
  (is (= 5385 (:duration (player/with-duration {:current-time 630 :duration nil} {:duration 5385})))
      "the library's, until the element knows its own")
  (is (= 5973 (:duration (player/with-duration {:duration 5973} {:duration 5385})))
      "which goes first")
  (is (nil? (:duration (player/with-duration {:duration nil} {})))))

(deftest the-time-left
  (is (= 4755 (player/remaining {:current-time 630 :duration 5385})))
  (is (nil? (player/remaining {:current-time 630 :duration nil}))))

(def playing-there
  "What another tab told of an episode as it plays."
  {:id [:feed "ep"] :tab "there" :paused false :status :ready :current-time 100 :duration 600
   :playback-rate 1 :at 0 :changed 0})

(def playing-on-a-phone
  "The media state of an episode that another device plays, read from that
  device's document."
  (assoc playing-there :tab "its-tab" :device "phone" :started 0 :heartbeat-ms 15000))

(deftest what-a-tab-tells
  (is (= {:paused false :current-time 12.5 :id [:feed "ep"] :tab "t" :at 1000 :changed 1000}
         (player/told {:paused false :seeking false :current-time 12.5 :buffered [[0 20]]}
                      {:id [:feed "ep"]} "t" 1000))
      "its told-keys, and when, for playback/position and playback/newest")
  (is (= 900 (:started (player/told {:paused false} {:id [:feed "ep"] :started 900} "t" 1000)))
      "with the time at which its element began to play")
  (is (true? (:paused (player/told {:paused false :status :error :error {:code :network}}
                                   {:id [:feed "ep"]} "t" 1000)))
      "and paused once its element failed, which HTML leaves unpaused"))

(deftest when-an-element-began-to-play
  (is (= 5000 (player/start {} 5000)))
  (is (= 9001 (player/start {:elsewhere {:started 9000}} 5000))
      "just after the playback that it takes over, e.g. from a device whose clock is ahead"))

(deftest what-a-device-tells
  (let [told (player/told {:paused false :current-time 12.5} {:id [:feed "ep"] :started 900} "t" 1000)
        body (player/document told 15)]
    (is (= "phone.playing" (player/document-name "phone")))
    (is (= (assoc told :heartbeat-ms 15000 :device "phone")
           (player/from-document "phone.playing" body))
        "what its tab tells, how often, and the device by the document's name")
    (is (nil? (player/from-document "phone.edn" body)) "but not from a document of a sync")
    (is (nil? (player/from-document "phone.playing" "{:id")) "nor from one that can't be read")
    (is (nil? (player/from-document "phone.playing" "{:paused false}")) "or that names no episode")))

(deftest the-newest-that-a-tab-told-of
  (let [paused (assoc playing-there :paused true :at 500 :changed 500)
        other  (assoc playing-there :tab "other" :at 300 :changed 300)
        phone  (assoc playing-on-a-phone :at 500)]
    (is (= playing-there (player/heard nil playing-there 600)))
    (is (= paused (player/heard playing-there paused 600)) "a tab's newer state in place of its older")
    (is (= other (player/heard playing-there other 600)) "another tab that plays in place of one that played")
    (is (= other (player/heard other paused 600))
        "but not a pause of a tab after the one that plays took the play lock from it")
    (is (= phone (player/heard nil phone 600)) "another device that plays")
    (is (nil? (player/heard nil (assoc phone :paused true) 600))
        "but not one that stopped before this tab heard of it, e.g. yesterday")
    (is (nil? (player/heard nil phone 60000)) "nor one that fell silent while it played")
    (is (= (assoc phone :paused true) (player/heard phone (assoc phone :paused true) 600))
        "unless it's the one that played, which this tab follows to where it stopped")))

(deftest one-player-across-the-tabs
  (let [here  {:id [:feed "here"] :media {:paused true :current-time 30}}
        there (assoc here :elsewhere playing-there :now 12000)]
    (is (= playing-there (player/elsewhere there)) "another tab plays")
    (is (nil? (player/elsewhere (assoc-in there [:media :paused] false)))
        "but not while this tab's element does, as it took the play lock")
    (is (nil? (player/elsewhere (assoc there :now 16000)))
        "nor once it hasn't told of it for three heartbeats")
    (is (= [:feed "ep"] (player/shown-id there)))
    (is (= [false 112 600] ((juxt :paused :current-time :duration) (player/shown-media there)))
        "the player shows it where it has come to by now")
    (is (= :elsewhere (player/playing there [:feed "ep"])))
    (is (nil? (player/playing there [:feed "here"])))
    (is (= [:feed "here"] (player/shown-id here)))
    (is (= {:paused true :current-time 30} (player/shown-media here)) "or else its own")
    (is (= :here (player/playing (assoc-in here [:media :paused] false) [:feed "here"])))
    (is (nil? (player/playing here [:feed "here"])) "unless it's paused")
    (is (nil? (player/playing (update here :media assoc :paused false :error {:code :src-not-supported})
                              [:feed "here"]))
        "or failed, e.g. at a dead file")
    (is (nil? (player/playing here nil)))))

(deftest one-player-across-the-devices
  (let [here  {:id [:feed "here"] :started 5000 :media {:paused true :current-time 30 :volume 0.5 :muted true}}
        there (assoc here :elsewhere playing-on-a-phone :now 12000)
        plays (assoc-in here [:media :paused] false)]
    (is (= playing-on-a-phone (player/elsewhere there) (player/another-device there))
        "another device plays")
    (is (some? (player/elsewhere (assoc there :now 40000)))
        "also seconds after its last state, since a device tells less often than a tab")
    (is (nil? (player/elsewhere (assoc there :now 50000))) "but not after three times that long")
    (is (nil? (player/another-device (assoc there :elsewhere playing-there))) "and a tab is no device")
    (is (= [:feed "ep"] (player/shown-id there)))
    (is (= [112 0.5 true] ((juxt :current-time :volume :muted) (player/shown-media there)))
        "the player shows its position by now, at this device's own volume")
    (is (nil? (player/playing there [:feed "ep"]))
        "its episode has Play here, since no Pause reaches a device")
    (is (= "Playing on Phone" (player/place-text there "Phone")))
    (is (= "Playing on another device" (player/place-text there nil)) "before the device has a name")
    (is (nil? (player/place-text here "Phone")))
    (is (= ["Phone" "another device" nil]
           [(player/place-name there "Phone") (player/place-name there nil) (player/place-name here "Phone")]))
    (is (player/taken-over? plays (assoc playing-on-a-phone :started 6000 :at 7000) 7000)
        "a device that began to play after this tab's element takes over from it")
    (is (not (player/taken-over? plays (assoc playing-on-a-phone :at 7000) 7000))
        "but not one that began before it, which this tab took over from")
    (is (not (player/taken-over? plays (assoc playing-on-a-phone :started 6000 :at 7000 :paused true) 7000))
        "nor one that doesn't play")
    (is (not (player/taken-over? here (assoc playing-on-a-phone :started 6000 :at 7000) 7000))
        "and there's nothing to take over from a paused element")))

(deftest when-the-other-devices-hear-at-once
  (let [paused  {:id [:feed "ep"] :media {:paused true :playback-rate 1}}
        playing (assoc-in paused [:media :paused] false)
        told?   player/told-anew?]
    (is (player/began? paused playing) "an episode begins to play")
    (is (player/began? playing (assoc playing :id [:feed "next"])) "or another one does")
    (is (not (player/began? playing (assoc-in playing [:media :current-time] 5))))
    (is (not (player/began? playing paused)))
    (is (told? paused playing) "as it begins")
    (is (told? playing paused) "as it stops")
    (is (told? playing (assoc-in playing [:media :playback-rate] 1.5)) "at another rate")
    (is (told? (assoc-in playing [:media :seeking] true) playing) "and as a seek ends")
    (is (not (told? playing (assoc-in playing [:media :current-time] 5)))
        "but not as the position moves on, since they work that out themselves")
    (is (not (told? paused (assoc-in paused [:media :current-time] 5)))
        "nor when a paused element moves")))

(deftest a-change-of-the-clock-alone
  (let [here  (state {})
        there (state {:media {:paused true :current-time 30} :elsewhere playing-there :now 12000})]
    (is (player/clock-only? here (assoc-in here [:player :media :current-time] 76))
        "the position of the episode that plays here")
    (is (player/clock-only? there (assoc-in there [:player :now] 13000))
        "or of the one that plays in another tab, as the clock moves it on")
    (is (not (player/clock-only? here (assoc-in here [:player :media :paused] true))) "but not a pause")
    (is (not (player/clock-only? here (assoc-in here [:player :media :duration] 3601)))
        "nor a new duration")
    (is (not (player/clock-only? here (assoc-in here [:player :buffering?] true))) "nor a wait for data")
    (is (not (player/clock-only? there (assoc-in there [:player :now] 16000)))
        "nor the other tab falling silent")
    (is (not (player/clock-only? here (-> here
                                          (assoc-in [:player :media :current-time] 76)
                                          (assoc :episodes (into {} episodes)))))
        "nor a change of any other part of the state, even to an equal value")))

(deftest a-start-before-the-end
  (is (= 754 (player/start-time 3600 754)))
  (is (nil? (player/start-time 3600 3600)) "not at the end, which would only mark it played")
  (is (nil? (player/start-time 3600 5000)) "nor past it")
  (is (= 5000 (player/start-time nil 5000)) "unless the duration is unknown")
  (is (nil? (player/start-time 3600 nil))))

(deftest a-step-that-moves-on
  (is (player/moved-on? [[:stop [:feed "ep"]] [:played [:feed "ep"]] [:play [:feed "next"]]])
      "stops the episode in its outro and plays the next")
  (is (player/moved-on? [[:play [:feed "next"]]]) "or skips to the next")
  (is (not (player/moved-on? [[:seek [:feed "ep"] 600] [:played [:feed "ep"]]])) "but a seek doesn't")
  (is (not (player/moved-on? []))))

(deftest the-playback-that-the-player-shows
  (let [pb (player/shown-playback (state {}))]
    (is (= ["Episode 7" "A Show" "https://example.org/a.jpg"] ((juxt :title :show :artwork) pb)))
    (is (= "News" (:title (player/chapter-at pb 75))) "with the chapters read of its files")
    (is (identical? pb (player/shown-playback (state {:media {:paused false :current-time 76}})))
        "made again only when what it's made of changes")
    (is (nil? (player/shown-playback (state {:id nil}))) "and none without an episode")))

(deftest what-the-status-line-says
  (is (nil? (player/status-text {:media {:paused false}} nil)))
  (is (= "Playing in another tab."
         (player/status-text {:media {:paused true} :elsewhere playing-there :now 0} nil)))
  (is (= "Playing on Phone." (player/status-text {:media {:paused true}} "Playing on Phone")))
  (is (re-find #"couldn't be played" (player/status-text {:media {:error {:code :src-not-supported}}} nil)))
  (is (= "Press Play to start." (player/status-text {:answer {:refused :not-allowed}} nil)))
  (is (= "Loading…" (player/status-text {:buffering? true} nil))))
