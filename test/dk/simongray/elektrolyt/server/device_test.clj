(ns dk.simongray.elektrolyt.server.device-test
  "The server as one of the listener's devices, on temporary folders with
  a feed served by a stub: its step through the sync folder, what it saves
  for a restart, the gpodder API behind the server's routes, and a device
  for each listener where the server tells them apart."
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [cognitect.transit :as transit]
            [dk.simongray.elektrolyt.server :as server]
            [dk.simongray.elektrolyt.server.device :as device]
            [dk.simongray.like-minded :as like-minded]
            [dk.simongray.like-minded.store.encrypted :as encrypted]
            [dk.simongray.like-minded.store.folder :as folder]
            [dk.simongray.mind-meld :as crdt]
            [dk.simongray.podcast.app.feeds :as feeds]
            [dk.simongray.podcast.app.library :as library]
            [dk.simongray.podcast.feed.guid :as guid]
            [dk.simongray.podcast.feed.rss :as rss]
            [dk.simongray.podcast.profile :as profile]
            [dk.simongray.podcast.util.json :as json]
            [io.pedestal.connector.test :refer [response-for]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defn- with-temp-dir
  "Call `f` with a fresh temporary directory, a `java.io.File`, and delete
  it with everything in it afterwards."
  [f]
  (let [dir (.toFile (Files/createTempDirectory "device-test" (make-array FileAttribute 0)))]
    (try
      (f dir)
      (finally
        (doseq [file (reverse (file-seq dir))]
          (io/delete-file file true))))))

(def url "https://a.example/rss")

(def id
  [(guid/from-url url) "a1"])

(def feed
  (rss/parse (str "<rss version=\"2.0\"><channel><title>A</title>"
                  "<item><title>One</title><guid>a1</guid>"
                  "<enclosure url=\"https://a.example/1.mp3\" type=\"audio/mpeg\" length=\"1\"/></item>"
                  "</channel></rss>")))

(defn- fetch
  "The feed at `u`, as podcast-clj's fetch returns it, without the
  network."
  [u _]
  {:status 200 :url u :feed feed})

(defn- phone-synced!
  "Sync a phone that subscribes to the feed and is ten minutes into its
  episode through the sync folder `dir`, after it has removed the devices
  with the ids `removed`."
  ([dir]
   (phone-synced! dir []))
  ([dir removed]
   (like-minded/sync! (reduce #(crdt/retire %1 %2 #inst "2026-01-01T01:00:01Z")
                              (-> (profile/make "phone")
                                  (profile/subscribe (first id) {:url url :title "A"} #inst "2026-01-01T01:00:00Z")
                                  (profile/progress id 600 3600 #inst "2026-01-01T01:00:01Z"))
                              removed)
                      [(library/backend (folder/store (str dir)))]
                      (assoc profile/sync-options :at #inst "2026-01-01T01:00:02Z"))))

(defn- actions
  "The episodes and positions that the gpodder API of the connector `c`
  returns, for a request with the `headers`."
  [c headers]
  (let [{:keys [status body]} (response-for c :get "/api/2/episodes/simon.json?since=0"
                                            :headers (merge {"authorization" "Basic c2ltb246eA=="}
                                                            headers))]
    (if (= 200 status)
      (map (juxt #(get % "episode") #(get % "position"))
           (get (json/parse (str body)) "actions"))
      status)))

(defn- info
  "What the connector `c` tells the page that it offers, for a request
  with the `headers`."
  [c headers]
  (transit/read
   (transit/reader (io/input-stream (.getBytes ^String (:body (response-for c :get "/api/server"
                                                                            :headers headers))
                                               "UTF-8"))
                   :json)))

(deftest the-server-as-a-device
  (with-temp-dir
    (fn [dir]
      (let [sync-dir (io/file dir "sync")
            data-dir (io/file dir "device")
            registry (device/registry (str sync-dir) (str data-dir))
            c        (server/connector {:port       8400
                                        :client-dir "public"
                                        :sync-dir   (str sync-dir)
                                        :devices    registry})]
        (phone-synced! sync-dir)
        (testing "a step syncs through the folder and fetches the listener's feeds"
          (let [library (device/step! registry "" {:fetch fetch})]
            (is (= 600 (:position (profile/episode-entry (:profile library) id))) "the phone's progress")
            (is (not (library/loaded? library (first id))) "with no feed left in memory")
            (is (.isFile (io/file sync-dir "elektrolyt-server.edn")) "its own document among the listener's")
            (is (.isFile (io/file data-dir "library.edn")) "and its feeds in its data folder")))
        (testing "the gpodder API names the phone's episode by the feed that the server fetched"
          (is (= [["https://a.example/1.mp3" 600]] (actions c {})))
          (is (.isFile (io/file sync-dir "elektrolyt-server-gpodder.edn")) "as a device of its own")
          (is (.isFile (io/file data-dir "gpodder-book.edn"))))
        (testing "what an app uploads reaches the listener's other devices"
          (is (= 200 (:status (response-for c :post "/api/2/subscriptions/simon/phone.json"
                                            :headers {"authorization" "Basic c2ltb246eA=="}
                                            :body "{\"add\": [\"https://b.example/rss\"]}"))))
          (is (= 400 (:status (response-for c :post "/api/2/subscriptions/simon/phone.json"
                                            :headers {"authorization" "Basic c2ltb246eA=="}
                                            :body "{\"add\": 5}")))
              "and a body of another shape is refused")
          (is (contains? (set (map :url (vals (profile/subscriptions
                                               (:profile (device/step! registry "" {:fetch fetch}))))))
                         "https://b.example/rss")))
        (testing "the server says so to the page, with the ids of its two devices"
          (is (= {:gpodder? true :own-devices #{"elektrolyt-server" "elektrolyt-server-gpodder"}}
                 (select-keys (info c {}) [:gpodder? :own-devices]))))
        (testing "after a restart, the saved feeds are read back rather than fetched"
          (let [again   (device/registry (str sync-dir) (str data-dir))
                asked   (atom [])
                library (device/step! again "" {:fetch (fn [u o] (swap! asked conj u) (fetch u o))})]
            (is (= [] @asked))
            (is (= (feeds/slim feed)
                   (get-in (:library (library/load! library (folder/store (str data-dir)) :all))
                           [:feeds (first id) :feed])))))))))

(deftest a-folder-with-sealed-documents
  (with-temp-dir
    (fn [dir]
      (let [sync-dir (io/file dir "sync")
            data-dir (io/file dir "device")
            registry (device/registry (str sync-dir) (str data-dir))
            c        (server/connector {:port       8400
                                        :client-dir "public"
                                        :sync-dir   (str sync-dir)
                                        :devices    registry})
            phones   (io/file sync-dir "phone.edn")
            servers  #(filter (fn [name] (re-find #"^elektrolyt-server" name)) (.list sync-dir))]
        (phone-synced! sync-dir)
        (device/step! registry "" {:fetch fetch})
        (actions c {})
        (is (= 2 (count (servers))) "the server's two documents, before the listener seals")
        (spit phones (encrypted/encrypt (slurp phones) "a passphrase" {:iterations 1000}))
        (testing "the step that meets a sealed document is the device's last"
          (is (nil? (device/step! registry "" {:fetch fetch})))
          (is (= [] (servers)) "and the server's own documents go, which were in the clear")
          (is (empty? (.list data-dir)) "with the feeds and the book that it saved"))
        (testing "the gpodder API is refused there, and the page isn't told of one"
          (is (= 403 (actions c {})))
          (is (nil? (:gpodder? (info c {}))))
          (is (= [] (servers)) "and nothing is written again"))
        (testing "once the documents are plain again, the server is a device again"
          (io/delete-file phones)
          (phone-synced! sync-dir)
          (is (some? (device/step! registry "" {:fetch fetch})))
          (is (= [["https://a.example/1.mp3" 600]] (actions c {}))))
        (testing "a gpodder app's call meets the seal before the device's next step"
          (is (= 2 (count (servers))))
          (spit phones (encrypted/encrypt (slurp phones) "a passphrase" {:iterations 1000}))
          (is (= 403 (actions c {})))
          (is (= [] (servers)) "and writes nothing beside it"))
        (testing "a call that ends after a step found the seal is refused, and what it wrote goes"
          (io/delete-file phones)
          (phone-synced! sync-dir)
          (let [{:keys [devices]} registry
                made (device/device! registry "")]
            (swap! devices assoc-in ["" :gpodder]
                   (fn [request]
                     (swap! devices assoc "" :sealed)
                     ((:gpodder made) request)))
            (is (= 403 (actions c {})))
            (is (= [] (servers)))))))))

(deftest a-device-that-the-listener-removed
  (testing "each id has a generation, which goes past those that the profile has as removed"
    (let [removed #(reduce (fn [p id] (crdt/retire p id #inst "2026-01-01T01:00:00Z")) (profile/make "phone") %)]
      (is (= {:library "elektrolyt-server" :gpodder "elektrolyt-server-gpodder"} (device/ids "")))
      (is (= {:library "elektrolyt-server-2" :gpodder "elektrolyt-server-gpodder"}
             (device/ids "" {:library 2})))
      (is (re-matches #"elektrolyt-server-[0-9a-f]{8}-1" (:library (device/ids "alice@example.com" {:library 1}))))
      (is (= {:library 0 :gpodder 0} (device/next-generations "" nil (removed []))))
      (is (= {:library 2 :gpodder 0}
             (device/next-generations "" nil (removed ["elektrolyt-server" "elektrolyt-server-1"]))))
      (is (= {:library 1 :gpodder 3}
             (device/next-generations "" {:library 1 :gpodder 2} (removed ["elektrolyt-server-gpodder-2"]))))))
  (with-temp-dir
    (fn [dir]
      (let [sync-dir (io/file dir "sync")
            data-dir (io/file dir "device")
            registry (device/registry (str sync-dir) (str data-dir))
            c        (server/connector {:port       8400
                                        :client-dir "public"
                                        :sync-dir   (str sync-dir)
                                        :devices    registry})
            later    #{"elektrolyt-server-1" "elektrolyt-server-gpodder-1"}]
        (phone-synced! sync-dir)
        (device/step! registry "" {:fetch fetch})
        (actions c {})
        (phone-synced! sync-dir ["elektrolyt-server" "elektrolyt-server-gpodder"])
        (testing "the step that reads of it gives both devices a new id"
          (device/step! registry "" {:fetch fetch})
          (is (= later (:own-devices (info c {})))))
        (testing "under which they sync again"
          (device/step! registry "" {:fetch fetch})
          (is (= [["https://a.example/1.mp3" 600]] (actions c {})))
          (is (every? #(.isFile (io/file sync-dir (str % ".edn"))) later)))
        (testing "and which a restart keeps"
          (is (= later
                 (set (vals (:ids (device/device! (device/registry (str sync-dir) (str data-dir)) "")))))))))))

(deftest a-server-that-is-no-device
  (let [c (server/connector {:port 8400 :client-dir "public"})]
    (is (= 404 (:status (response-for c :get "/api/2/episodes/simon.json?since=0"))))))

(deftest a-device-for-each-listener
  (with-temp-dir
    (fn [dir]
      (let [sync-dir (io/file dir "sync")
            registry (device/registry (str sync-dir) (str (io/file dir "device")))
            c        (server/connector {:port            8400
                                        :client-dir      "public"
                                        :sync-dir        (str sync-dir)
                                        :listener-header "x-listener"
                                        :devices         registry})]
        (phone-synced! (io/file sync-dir "alice@example.com"))
        (.mkdirs (io/file sync-dir "bob@example.com"))
        (is (= #{"alice@example.com" "bob@example.com"} (set (device/folders registry true)))
            "one for each listener's folder")
        (is (= [""] (device/folders registry false)) "and one for the folder itself without listeners")
        (doseq [folder (device/folders registry true)]
          (device/step! registry folder {:fetch fetch}))
        (is (= [["https://a.example/1.mp3" 600]] (actions c {"x-listener" "Alice@example.com"})))
        (is (= [] (actions c {"x-listener" "bob@example.com"})) "each listener's own episodes")
        (is (= 403 (actions c {})) "and nobody's without a name")
        (is (.isFile (io/file dir "device" "alice@example.com" "library.edn")))
        (testing "with ids of their own, so that one listener's sync doesn't hold up another's"
          (let [alices (device/ids "alice@example.com")]
            (is (re-matches #"elektrolyt-server-[0-9a-f]{8}" (:library alices)))
            (is (not= alices (device/ids "bob@example.com")))
            (is (.isFile (io/file sync-dir "alice@example.com" (str (:library alices) ".edn"))))
            (is (= (set (vals alices))
                   (:own-devices (info c {"x-listener" "alice@example.com"}))))))))))
