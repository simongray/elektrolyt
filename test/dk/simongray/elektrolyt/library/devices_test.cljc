(ns dk.simongray.elektrolyt.library.devices-test
  (:require [clojure.test :refer [deftest is]]
            [dk.simongray.elektrolyt.library.devices :as devices]))

(def at
  #?(:clj (java.util.Date. 1000000) :cljs (js/Date. 1000000)))

(deftest a-server-with-a-sync-folder
  (is (devices/offered? {:server {:sync? true}}))
  (is (not (devices/offered? {:server {:sync? false}})))
  (is (not (devices/offered? {})) "not before the server says what it offers"))

(deftest how-the-last-sync-went
  (is (nil? (devices/last-sync {:library {:sync {}}})) "nothing before the first")
  (is (= {:at at :failed? false}
         (devices/last-sync {:library {:sync {:at at :failures 0}}})))
  (is (= {:at at :failed? true}
         (devices/last-sync {:library {:sync {:at at :failures 2}}}))
      "a failure, until a sync goes through again"))

(deftest what-settings-says-of-a-sync-that-was-asked-for
  (is (= ["Syncing…" "Synced." "Another tab is syncing." "Couldn't sync." "Couldn't sync."]
         (map devices/status-text [:syncing :synced :busy :failed nil]))
      "a failure too when the library couldn't sync at all"))
