(ns dk.simongray.elektrolyt.ui.home-test
  (:require [clojure.test :refer [deftest is]]
            [dk.simongray.podcast.app.library :as library]
            [dk.simongray.podcast.profile :as profile]
            [dk.simongray.elektrolyt.library.queue-test :refer [state]]
            [dk.simongray.elektrolyt.library.shows :as shows]
            [dk.simongray.elektrolyt.ui.home :as home]
            [dk.simongray.elektrolyt.ui-test :refer [elements nodes text-of]]))

(deftest the-start-of-the-queue
  (let [x (home/up-next (state true 1 2 3 4))]
    (is (= ["Episode 1" "Episode 2" "Episode 3" "Episode 4"] (map text-of (elements :h3 x)))
        "what plays and the next three")
    (is (re-find #"Paused.*A Show" (text-of (first (elements :article.queue-episode x))))
        "marked as paused while the player has it and doesn't play")
    (is (re-find #"Now playing.*A Show"
                 (text-of (first (elements :article.queue-episode
                                           (home/up-next (assoc-in (state true 1 2) [:player :media :paused] false))))))
        "and as playing while it plays")
    (is (= "The whole queue: 4 episodes, 40m" (text-of (elements :p.list-more x)))
        "and a link to the whole queue")
    (is (= "/queue" (:href (second (first (elements :a (elements :p.list-more x))))))))
  (is (re-find #"Nothing in the queue" (text-of (home/up-next (state false))))))

(defn headings
  "The text of the h2s of the content of Home in the `state`, with an id
  in their tags or not."
  [state]
  (->> (nodes (home/content state))
       (filter #(and (vector? %) (re-find #"^:h2\b" (str (first %)))))
       (map text-of)))

(deftest about-first-for-a-new-listener
  (is (= ["About" "Up next" "You might like"] (headings {:library (library/make "test")})))
  (is (= ["Up next" "You might like" "About"] (headings (state false)))
      "and last for one who has shows")
  (is (= ["Up next" "You might like" "About"]
         (headings {:library (library/update-profile (library/make "test") profile/subscribe
                                                     "g" {:url "https://example.org/new.xml"})}))
      "including a show whose feed isn't fetched yet")
  (is (= ["About"] (headings {})) "and alone without the library"))

(deftest about-under-the-shorter-list
  (let [about [:section {:aria-labelledby "about"}]]
    (is (= [:div.columns.first-short about]
           ((juxt first #(subvec (nth % 3) 0 2)) (home/content (state false))))
        "in the columns, marked to go under an empty queue's text")
    (is (= [:div.columns about]
           ((juxt first #(subvec (nth % 3) 0 2)) (home/content (state true 1 2))))
        "and under the picks beside a queue")))

(deftest no-counting-of-episodes
  (with-redefs [shows/all-shows #(throw (ex-info "counted the episodes" {}))]
    (is (= ["Up next" "You might like" "About"] (headings (state false))))))

(deftest what-about-says-of-the-build
  (let [time #inst "2026-12-27T10:04:39Z"]
    (is (re-find #"^Build 46d787f of .+ at .+\.$"
                 (text-of (home/build-line {:commit "46d787f0123456789abcdef" :time time})))
        "the start of the commit and when it was built")
    (is (re-find #"^Built on .+ at .+\.$" (text-of (home/build-line {:time time})))
        "the time alone where the commit isn't known")
    (is (= "A development build." (text-of (home/build-line nil))))
    (is (re-find #"A development build\.$" (text-of (home/content {})))
        "at the end of About")))
