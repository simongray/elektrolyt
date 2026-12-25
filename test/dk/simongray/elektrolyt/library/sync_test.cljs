(ns dk.simongray.elektrolyt.library.sync-test
  (:require [clojure.test :refer [deftest is testing]]
            [dk.simongray.podcast.app.library :as library]
            [dk.simongray.podcast.profile :as profile]
            [dk.simongray.podcast.profile.queue :as profile.queue]
            [dk.simongray.elektrolyt.library.operations :as operations]
            [dk.simongray.elektrolyt.library.sync :as sync]
            [dk.simongray.elektrolyt.player.audio :as audio]))

(def url "https://example.org/feed.xml")

(def feed
  {:rss/title "A Show"
   :rss/items (vec (for [i (range 1 4)]
                     {:rss/title       (str "Episode " i)
                      :rss/guid        {:content (str "ep" i)}
                      :rss/enclosure   {:url (str "https://example.org/" i ".mp3") :type "audio/mpeg"}
                      :itunes/duration 600}))})

(defn device
  "The library of the device `id`, subscribed to the show."
  [id]
  (library/subscribe (library/make id) url feed))

(def k
  (first (keys (:feeds (device "desktop")))))

(defn id [i] [k (str "ep" i)])

(defn queued [lib i]
  (library/update-profile lib profile.queue/enqueue (id i)))

(defn synced
  "The library `lib` as a sync leaves it that read the library `other` of
  another device: with the two profiles merged."
  [lib other]
  (update lib :profile profile/merge (:profile other)))

(deftest what-a-sync-gave-is-merged-in
  (let [desktop (library/make "desktop")
        phone   (queued (device "phone") 1)
        given   (synced desktop phone)
        merged  #(:library (operations/applied % [:library/synced given] {}))]
    (testing "a show and a queue from another device arrive"
      (is (contains? (profile/subscriptions (:profile (merged desktop))) k))
      (is (= [(id 1)] (profile.queue/queue (:profile (merged desktop))))))
    (testing "the show without its feed, which the next refresh fetches"
      (is (empty? (:feeds (merged desktop))))
      (is (some? (library/next-refresh (merged desktop)))))
    (testing "and what the listener did during the sync stays"
      (let [meanwhile (queued (device "desktop") 2)]
        (is (= #{(id 1) (id 2)}
               (set (profile.queue/queue (:profile (merged meanwhile))))))))))

(deftest when-a-library-can-sync
  (let [lib     (device "desktop")
        state   {:library lib :server {:sync-folder? true}}
        playing {:id (id 1) :media {:paused false}}]
    (is (sync/ready? state))
    (is (not (sync/ready? (dissoc state :library))) "not before the library is read")
    (is (not (sync/ready? (assoc state :server {:sync-folder? false})))
        "not without a way to sync, e.g. with a server that keeps no sync folder")
    (is (not (sync/ready? (update state :library
                                  #(:library (operations/applied % [:devices/retire "desktop"] {})))))
        "not once this browser has left")
    (is (not (sync/ready? (assoc state :player playing)))
        "not while an episode plays, whose position changes every few seconds")
    (is (sync/ready? (assoc state :player (assoc-in playing [:media :paused] true)))
        "but once it pauses")
    (testing "a library that never synced is due at once"
      (is (sync/due? state))
      (is (not (sync/due? (assoc state :player playing))))
      (is (nil? (sync/next-one (assoc state :server {})))))))

(deftest where-the-listener-left-off
  (let [state   {:library (queued (device "desktop") 1)}
        further (update state :library
                        #(:library (library/step % [:progress (id 1) 30 600] {})))]
    (is (= (id 1) (first (audio/left-off state))))
    (is (not= (audio/left-off state) (audio/left-off further))
        "changes with the position of the episode at the front of the queue")
    (is (= (audio/left-off state)
           (audio/left-off (update state :library queued 2)))
        "but not with the rest of the queue")
    (is (nil? (audio/left-off {})))))
