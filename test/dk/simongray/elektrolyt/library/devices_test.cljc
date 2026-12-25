(ns dk.simongray.elektrolyt.library.devices-test
  (:require [clojure.test :refer [deftest is testing]]
            [dk.simongray.mind-meld :as crdt]
            [dk.simongray.podcast.app.library :as library]
            [dk.simongray.podcast.profile :as profile]
            [dk.simongray.elektrolyt.library.devices :as devices]
            [dk.simongray.elektrolyt.library.operations :as operations]))

(defn instant
  "The instant `seconds` after the epoch."
  [seconds]
  #?(:clj (java.util.Date. (long (* 1000 seconds))) :cljs (js/Date. (* 1000 seconds))))

(def at
  (instant 1000))

(defn after
  "The library `lib` after the `operation` at `seconds`."
  [lib operation seconds]
  (:library (operations/applied lib operation {:at (instant seconds)})))

(defn synced
  "The library `lib` as a sync at `seconds` leaves it that read the whole
  library `other` of another device."
  [lib other seconds]
  (update lib :profile #(crdt/acknowledge (profile/merge % (:profile other))
                                          [(:profile other)]
                                          (instant seconds))))

(def mac
  (after (library/make "mac") [:devices/describe {:name "Firefox on Mac"}] 1000))

(def phone
  (after (library/make "phone") [:devices/describe {:name "Safari on iPhone"}] 2000))

(deftest the-way-that-a-browser-syncs
  (is (= {:kind :server} (devices/way {:server {:sync-folder? true}}))
      "the folder of a server that keeps one")
  (is (nil? (devices/way {:server {:sync-folder? false}})))
  (is (nil? (devices/way {})) "none before the server says what it offers"))

(deftest how-the-last-sync-went
  (is (nil? (devices/last-sync {:library {:sync {}}})) "nothing before the first")
  (is (= {:at at :failed? false}
         (devices/last-sync {:library {:sync {:at at :failures 0}}})))
  (is (= {:at at :failed? true}
         (devices/last-sync {:library {:sync {:at at :failures 2}}}))
      "a failure, until a sync goes through again"))

(deftest a-name-from-the-user-agent
  (is (= ["Firefox on Mac" "Safari on iPhone" "Edge on Windows" "Chrome on Android" "Chrome on Linux"]
         (map devices/default-name
              ["Mozilla/5.0 (Macintosh; Intel Mac OS X 10.15; rv:156.0) Gecko/20100101 Firefox/156.0"
               "Mozilla/5.0 (iPhone; CPU iPhone OS 18_4 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.4 Mobile/15E148 Safari/604.1"
               "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/152.0.0.0 Safari/537.36 Edg/152.0.0.0"
               "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/152.0.0.0 Mobile Safari/537.36"
               "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/152.0.0.0 Safari/537.36"]))
      "the browser and what it runs on, by the first name that fits")
  (is (= "A browser" (devices/default-name "curl/8.7.1")) "or neither"))

(deftest the-listener's-devices
  (let [both   (synced mac phone 3000)
        ahead  (after both [:settings/prefer {:skip-back 15}] 4000)
        others #(devices/others {:library %})]
    (is (= "Firefox on Mac" (devices/own-name {:library both})))
    (is (nil? (devices/own-name {:library (library/make "mac")})) "none before it's named")
    (is (= [{:id "phone" :name "Safari on iPhone" :last-active (instant 2000) :behind? false}]
           (others both))
        "the others, each active last when it last said something of itself")
    (is (= [true] (map :behind? (others ahead)))
        "and behind once this browser has a change that it hasn't merged")
    (is (empty? (others mac)) "none before a sync")
    (testing "a device that's removed is no longer listed"
      (let [{:keys [operation ui]} (devices/removed {:library both} "phone")]
        (is (empty? (others (after both operation 5000))))
        (is (= {:group :sync :text "Removed Safari on iPhone."} (:settings-status (ui {}))))))
    (testing "the listener's name for this browser, unless it's blank"
      (is (= "Study" (devices/own-name {:library (after both (:operation (devices/renamed " Study ")) 5000)})))
      (is (nil? (devices/renamed "  "))))))

(deftest a-browser-that-left
  (let [state  {:library (synced mac phone 3000) :server {:sync-folder? true}}
        left   (update state :library after [:devices/retire "mac"] 4000)
        joined (update left :library after [:devices/join "mac-2" {:name "Firefox on Mac"}] 5000)]
    (is (devices/syncs? state))
    (is (not (devices/syncs? (dissoc state :server))) "not without a way to sync")
    (is (devices/left? left) "by itself, or retired from another device")
    (is (not (devices/syncs? left)))
    (is (= "Firefox on Mac" (devices/own-name left)) "keeps its name for when it syncs again")
    (testing "and syncs again as a new device, from the start"
      (is (devices/syncs? joined))
      (is (= ["mac-2" "Firefox on Mac" {}]
             [(get-in joined [:library :profile :device])
              (devices/own-name joined)
              (get-in joined [:library :sync])]))
      (is (= ["Safari on iPhone"] (map :name (devices/others joined)))))))

(deftest what-settings-says-of-a-sync-that-was-asked-for
  (is (= ["Syncing…" "Synced." "Another tab is syncing." "Couldn't sync." "Couldn't sync."]
         (map devices/status-text [:syncing :synced :busy :failed nil]))
      "a failure too when the library couldn't sync at all"))
