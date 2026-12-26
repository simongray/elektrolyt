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
  (let [server {:server {:sync-folder? true}}
        folder {:kind :folder :name "Podcasts" :permission :granted}
        webdav {:kind :webdav :url "https://dav.example/podcasts/"}]
    (is (= {:kind :server} (devices/way server))
        "the folder of a server that keeps one")
    (is (nil? (devices/way {:server {:sync-folder? false}})))
    (is (nil? (devices/way {})) "none before the server says what it offers")
    (is (= folder (devices/way (assoc server :way folder)))
        "or the one that the listener chose in this browser, in place of the server's")
    (is (= webdav (devices/way {:way webdav})) "also on a server that keeps no folder")
    (testing "what the listener gave for another kind stays with the way"
      (is (= (assoc webdav :kind :server) (devices/way (assoc server :way (assoc webdav :kind :server)))))
      (is (nil? (devices/way {:way (assoc webdav :kind :server)}))
          "and the server's folder is no way where the server keeps none")
      (is (nil? (devices/way {:way (dissoc webdav :kind)}))))
    (is (= {:kind :server :passphrase "p"} (devices/way (assoc server :way {:passphrase "p"})))
        "a passphrase alone seals the server's folder")
    (is (= {:kind :server :path "/dav/0123456789abcdef/"}
           (devices/way (assoc-in server [:server :sync-path] "/dav/0123456789abcdef/")))
        "at the address of this listener's folder, where the server keeps one each")
    (testing "a saved way that couldn't be read is no way to sync, nor the server's folder in its place"
      (is (= {:kind :unread} (devices/way (assoc server :way {:kind :unread}))))
      (is (not (devices/runs? {:kind :unread})))
      (is (not (devices/syncs? (assoc server :library mac :way {:kind :unread})))))
    (testing "the kinds on offer, by what the server keeps and the browser can do"
      (is (= [:server :folder :webdav :files] (devices/kinds (assoc server :can-pick? true))))
      (is (= [:webdav :files] (devices/kinds {}))))
    (testing "the browser syncs on its own through a server or a folder"
      (is (= [true true true] (map devices/runs? [{:kind :server} folder webdav])))
      (is (= [false false false]
             (map devices/runs? [nil {:kind :files} (assoc folder :permission :prompt)]))
          "not by hand, nor while the browser's permission for the folder has lapsed")
      (is (devices/syncs? (assoc server :library mac)))
      (is (not (devices/syncs? {:library mac :way {:kind :files}}))))
    (testing "devices see each other's writes within seconds only through a server"
      (is (= [true true false false false]
             (map devices/live? [{:kind :server} webdav folder {:kind :files} nil]))))))

(deftest the-address-of-a-folder-on-a-server
  (is (= "https://dav.example/podcasts/" (devices/folder-url "https://dav.example/podcasts")))
  (is (= "https://dav.example/podcasts/" (devices/folder-url "https://dav.example/podcasts/")))
  (is (nil? (devices/folder-url "")))
  (is (nil? (devices/folder-url nil))))

(deftest the-webdav-folder-that-the-listener-asks-for
  (let [kept {:kind     :files
              :name     "Podcasts"
              :url      "https://dav.example/podcasts/"
              :username "simon"
              :password "kept"}]
    (is (= {:kind :webdav :url "https://dav.example/p/"}
           (devices/webdav-way nil {:kind :webdav :url "https://dav.example/p"}))
        "the address alone, for a server that asks for no user")
    (is (= (assoc kept :kind :webdav) (devices/webdav-way kept nil))
        "the kept folder as it was, with what the browser keeps for the other kinds")
    (is (= "typed" (:password (devices/webdav-way kept {:password "typed"}))))
    (is (= ["https://dav.example/other/" "simon" "kept"]
           ((juxt :url :username :password)
            (devices/webdav-way kept {:url "https://dav.example/other/"})))
        "another folder on the same server keeps the password")
    (is (= ["https://elsewhere.example/" "simon" nil]
           ((juxt :url :username :password)
            (devices/webdav-way kept {:url "https://elsewhere.example/"})))
        "which never goes to another server")
    (is (= {:kind :webdav :name "Podcasts" :url "https://dav.example/podcasts/"}
           (devices/webdav-way kept {:username ""}))
        "a blank user name is none, and takes the password with it")))

(deftest what-settings-says-of-a-folder-that-didnt-work
  (let [said #(devices/check-text {:checks (for [[id ok?] %] {:id id :ok? ok?})})]
    (is (re-find #"^Couldn't reach that address" (said [[:store/reachable false]])))
    (is (re-find #"refused that user name and password"
                 (said [[:store/reachable true] [:store/authenticated false]])))
    (is (re-find #"can't be read and written"
                 (said [[:store/reachable true] [:store/authenticated true] [:store/put false]])))
    (is (re-find #"can't be read and written"
                 (said [[:store/reachable true] [:store/conflicts false] [:store/delete false]]))
        "a server that takes a stale write is no failure, so the next one counts")
    (is (re-find #"^Couldn't reach that address" (devices/check-text nil))
        "also for a check that gave no report")))

(deftest what-settings-says-of-sealed-documents
  (is (nil? (devices/seal-text nil true)))
  (is (nil? (devices/seal-text nil false)))
  (is (re-find #"Enter their passphrase" (devices/seal-text :needed true)))
  (is (re-find #"doesn't open your other devices' documents" (devices/seal-text :wrong true)))
  (is (re-find #"isn't served over HTTPS" (devices/seal-text :needed false))
      "a page that can't seal says why it can't open them"))

(deftest what-settings-says-of-a-folder-loaded-by-hand
  (is (= "Loaded the folder." (devices/load-text {:outcome :synced :new? true})))
  (is (= "The folder had nothing new." (devices/load-text {:outcome :synced})))
  (is (= "A document in the folder couldn't be read."
         (devices/load-text {:outcome :synced :report [{:id :sync/unreadable-document}]})
         (devices/load-text {:outcome :synced :report [{:id :sync/newer-format}] :new? true}))
      "rather than nothing new, when a document was left out")
  (is (= "The folder couldn't be read." (devices/load-text {:outcome :failed})))
  (is (= "The folder couldn't be read with this browser's passphrase."
         (devices/load-text {:outcome :failed :passphrase? true})))
  (is (= "Another tab is syncing." (devices/load-text {:outcome :busy}))))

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
      "a failure too when the library couldn't sync at all")
  (is (re-find #"^This browser wrote nothing" (devices/status-text :sealed))
      "a browser that can't open the sealed documents only reads"))
