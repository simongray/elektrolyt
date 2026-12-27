(ns dk.simongray.elektrolyt.episode.ui-test
  (:require [clojure.test :refer [deftest is testing]]
            [dk.simongray.podcast.app.library :as library]
            [dk.simongray.podcast.profile :as profile]
            [dk.simongray.elektrolyt.episode :as episode]
            [dk.simongray.elektrolyt.episode-test :as episode-test]
            [dk.simongray.elektrolyt.episode.ui :as episode-ui]
            [dk.simongray.elektrolyt.ui :as ui]
            [dk.simongray.elektrolyt.ui.controls :as controls]
            [dk.simongray.elektrolyt.ui.icons :as icons]
            [dk.simongray.elektrolyt.ui.links :as links]
            [dk.simongray.elektrolyt.ui-test :refer [elements lang-of nodes spoken text-of]]))

(defn episode-page
  "The state of the Episode page of the second episode of the test's feed,
  as the Show page loaded it, at the query `t`, with the `more` state
  merged in."
  ([t]
   (episode-page t {}))
  ([t more]
   (-> (episode-test/loaded false)
       (assoc :route {:name         :route/episode
                      :path-params  {:guid episode-test/g :hash episode-test/hash-2}
                      :query-params (cond-> {:url episode-test/url} t (assoc :t t))})
       (merge more))))

(deftest the-chapters-on-request
  (let [page   (episode-ui/route-page (episode-page nil))
        closed (episode-ui/chapters {} page [{:start-time 0 :title "Intro"}])
        [_ attrs] (first (elements :button.disclosure closed))]
    (is (empty? (elements :li closed)) "closed at first")
    (is (= ["false" "chapters-content"] ((juxt :aria-expanded :aria-controls) attrs)))
    (is (= [[:store/assoc-in [:open [:chapters (:id page)]] true]] (get-in attrs [:on :click]))
        "until the button of its heading opens them")))

(deftest the-chapters-and-their-links
  (let [page  (assoc (episode-ui/route-page (episode-page nil)) :language "de")
        items (->> (episode-ui/chapters {:open {[:chapters (:id page)] true}} page
                                        [{:start-time 0 :title "Intro" :url "https://example.org/intro"}
                                         {:start-time 60 :title "Sneaky" :url "javascript:alert(1)"}
                                         {:start-time 90 :url "https://example.org/untitled"}
                                         {:start-time 120 :title "Plain"}])
                   (elements :li))]
    (is (= [(links/new-tab [:a {:href "https://example.org/intro" :lang "de"} "Intro"])
            [:span {:lang "de"} "Sneaky"]
            (links/new-tab [:a {:href "https://example.org/untitled" :lang "de"} "https://example.org/untitled"])
            [:span {:lang "de"} "Plain"]]
           (map last items))
        "a link to the web alone, in a new tab, the URL of a chapter without a title, and the feed's language")
    (is (nil? (lang-of :a (first items))) "but not on the time, which is the page's")))

(deftest a-time-links-to-the-page-and-plays
  (let [page (episode-ui/route-page (episode-page nil))
        [_ {:keys [href on]} _] (episode-ui/time-link page 754 "12:34")]
    (is (re-find #"\?url=.*&t=754$" href) "a link that can be copied or opened")
    (is (= [[:event/prevent-default] [:player/play (episode/playable page) 754]]
           (:click on))
        "a click that plays from there")))

(deftest the-start-of-a-link
  (is (= 73 (episode-ui/link-time (episode-page "73"))))
  (is (= 73 (episode-ui/link-time (episode-page "1m13s"))))
  (is (nil? (episode-ui/link-time (episode-page nil)))))

(deftest the-play-button
  (let [page    (episode-ui/route-page (episode-page nil))
        playing #(hash-map :id %1 :media {:paused (not %2)})
        button  #(episode-ui/play-button page %1 %2 %3)]
    (is (= "Play" (text-of (button nil nil nil))))
    (is (= [controls/button icons/play] ((juxt first (comp :icon second)) (button nil nil nil)))
        "with the player's icon before its words")
    (is (= "Play from 1:13" (text-of (button nil nil 73))) "from the time of the link")
    (is (= [[:player/play (episode/playable page) 73]]
           (get-in (button nil nil 73) [1 :on :click])))
    (is (= "Resume" (text-of (button nil {:position 600} nil)))
        "where the listener left it")
    (is (= "Play" (text-of (button nil {:position 600 :played? true} nil))) "unless it's played")
    (is (= "Resume" (text-of (button (playing (:id page) false) {:position 600} nil)))
        "while it's paused")
    (is (= [[:player/pause]] (get-in (button (playing (:id page) true) nil nil) [1 :on :click]))
        "and Pause while it plays, with no aria-pressed")
    (is (= ["Pause" icons/pause] ((juxt text-of (comp :icon second)) (button (playing (:id page) true) nil nil))))
    (is (:data-waiting (second (button (assoc (playing (:id page) true) :buffering? true) nil nil)))
        "marked while it waits for data")
    (is (= "Play" (text-of (button (playing ["other" "x"] true) nil nil))) "while another one plays")
    (let [there {:id        ["other" "x"]
                 :media     {:paused true}
                 :elsewhere {:id (:id page) :paused false :current-time 100 :at 0}
                 :now       1000}]
      (is (= [[:player/pause]] (get-in (button there nil nil) [1 :on :click]))
          "and Pause while another tab plays it, as the player says")
      (is (= "Play" (text-of (button (assoc-in there [:elsewhere :paused] true) nil nil)))
          "but not once that tab paused it"))))

(deftest the-buttons-that-queue-it
  (let [page    (episode-ui/route-page (episode-page nil))
        buttons #(episode-ui/queue-buttons page %)
        texts   #(map text-of (buttons %))]
    (is (= ["Play next" "Play last"] (texts nil)))
    (is (= ["Unqueue"] (texts :queued)) "which turn into one once it's queued")
    (is (empty? (texts :current)) "none for the episode that plays")
    (is (= (controls/single-click [[:queue/add (episode/playable page) (:title page) true]
                                   episode-ui/queued-flight])
           (get-in (first (buttons nil)) [1 :on :click]))
        "Play next once for a double click on Unqueue, which turns into it, as its artwork flies to the queue")
    (is (= [icons/rows-plus-top icons/rows-plus-bottom icons/x]
           (map (comp :icon second) (concat (buttons nil) (buttons :queued))))
        "with icons that add a row at the top or the bottom, or take it out")
    (is (= (controls/single-click [[:queue/remove (:id page)]])
           (get-in (first (buttons :queued)) [1 :on :click]))
        "Unqueue once for a double click on Play next, which turns into it")))

(deftest the-buttons-that-mark-it
  (let [state   (episode-page nil)
        page    (episode-ui/route-page state)
        buttons #(remove nil? (episode-ui/mark-buttons %1 page %2))
        texts   #(map text-of (buttons %1 %2))
        serial  (episode-page nil {:feeds {episode-test/url
                                           {:feed   (-> episode-test/feed
                                                        (assoc :itunes/type "serial")
                                                        (update :rss/items (comp vec reverse)))
                                            :whole? true}}})
        earlier [[(first (:id page)) "https://example.org/?p=1"]]]
    (is (empty? (texts state nil)) "none for the episode alone, which its checkbox marks")
    (is (= ["Mark so far as played"] (texts serial nil))
        "but in a serial, a button for it and the episodes before it")
    (is (= [[:span.visually-hidden " as played"]]
           (elements :span.visually-hidden (first (buttons serial nil))))
        "whose last words are for a screen reader")
    (is (= (controls/single-click [[:played/mark-up-to (:id page) earlier]])
           (get-in (first (buttons serial nil)) [1 :on :click]))
        "once for a double click")
    (is (= icons/checks (get-in (first (buttons serial nil)) [1 :icon])))
    (is (empty? (texts serial {:played? true})) "but not once it's played")
    (let [played  {:profile (profile/mark-all-played (:profile (library/make "test")) earlier
                                                     #inst "2026-11-06T12:00:00Z")}
          undoing (assoc serial
                         :played-undo {:episode (:id page) :label "marking 2 episodes played" :ids earlier}
                         :library     played)]
      (is (= ["Undo marking 2 episodes played"] (texts undoing nil))
          "whose undo takes its place, since those are played by then")
      (is (= [[:span.visually-hidden " marking 2 episodes played"]]
             (elements :span.visually-hidden (first (buttons undoing nil))))
          "which shows as Undo alone")
      (is (empty? (texts (assoc-in undoing [:played-undo :label] nil) nil))
          "and no button for the undo of one mark, which unticking the checkbox is"))))

(deftest the-checkbox-that-marks-it
  (let [page  (episode-ui/route-page (episode-page nil))
        input #(first (elements :input (episode-ui/played-box page %)))]
    (is (= ["Done" "Done"] (map #(text-of (episode-ui/played-box page %)) [nil {:played? true}]))
        "one label, ticked or not")
    (is (= [false true] (map (comp :checked second input) [nil {:played? true}])))
    (is (= [[:played/mark (:id page) (:title page)]] (get-in (input nil) [1 :on :change])))
    (is (= [[:played/unmark (:id page) (:title page)]] (get-in (input {:played? true}) [1 :on :change]))
        "which a change takes off again")
    (is (= episode-ui/mark-id (get-in (input nil) [1 :id])) "where the focus goes after an undo")))

(deftest the-page-of-an-episode
  (let [x (ui/page (episode-page nil))]
    (is (= "Episode 2: The Present – Elektrolyt" (ui/document-title (episode-page nil))))
    (is (= ["h1" "h2" "h3" "h2" "h2"]
           (keep #(when (vector? %) (re-find #"^h[1-6]" (name (first %))))
                 (nodes (elements :main#main x))))
        "the title, Show notes, the notes' own heading below it, the Details and the picks")
    (let [[article] (elements :article.with-details x)]
      (is (= (pr-str [episode-test/g "https://example.org/?p=2"]) (:replicant/key (second article)))
          "the episode as an article, with a key of its own, so that its files are read when it mounts")
      (is (= [[:aside.details {:aria-labelledby "details"}] [:section {:aria-labelledby "episode-picks" :class "picks"}]]
             (map #(subvec % 0 2) (take-last 2 article)))
          "the Details after the show notes, and the picks after them")
      (let [[header] (elements :header.episode-intro article)]
        (is (= ["Episode 2: The Present" "A Show"] (map text-of (rest (second header))))
            "its header beginning with its heading, and its show as the subtitle")))))

(deftest a-long-title-across-the-page
  (let [state (episode-page nil)
        page  (episode-ui/route-page state)
        tag   #(first (episode-ui/intro state [:h1 %] (assoc page :title %)))]
    (is (= :header.episode-intro (tag (apply str (repeat 60 "a"))))
        "beside the artwork up to 60 characters")
    (is (= :header.episode-intro.long-title (tag (apply str (repeat 61 "a"))))
        "and marked for the layout past them")))

(deftest an-episode-in-its-shows-language
  (let [x (ui/page (assoc-in (episode-page nil) [:feeds episode-test/url :feed :rss/language] "de"))]
    (is (= "de" (lang-of :h1 x)) "its title")
    (is (= "de" (lang-of :a (elements :hgroup x))) "its show's title")
    (is (= "de" (lang-of :div.show-notes x)) "its notes, which the browser hyphenates by it"))
  (let [x (ui/page (episode-page nil))]
    (is (every? nil? (map #(lang-of % x) [:h1 :div.show-notes]))
        "none where the feed names no language, so the page's own applies")))

(deftest the-numbers-of-an-episode
  (is (= ["Season 2" "Episode 3" nil] (episode-ui/numbering-facts {:type "full" :season 2 :episode 3})))
  (is (= ["The Sequel" "Ch.3" "Bonus"]
         (episode-ui/numbering-facts {:type "bonus" :season 2 :season-name "The Sequel"
                                      :episode 204 :episode-display "Ch.3"}))
      "a season's name and an episode's display text in place of their numbers")
  (is (= [nil "Episode 3.5" "Trailer"] (episode-ui/numbering-facts {:type "trailer" :episode 3.5})))
  (is (= "3" (episode-ui/number-text 3.0))))

(deftest the-facts-of-an-episode
  (let [state (episode-page nil)
        page  (episode-ui/route-page state)
        intro #(episode-ui/intro state [:h1 "Episode 2"] (merge page %))]
    (is (= "Episode 2, 1h, Explicit, Done"
           (spoken (first (elements :p.facts (intro {:numbering {:type "full" :episode 2} :published nil
                                                     :explicit? true})))))
        "after the show, which is the heading's subtitle, with the checkbox that marks it played last")
    (is (= "Episode 2, 1h, From drpodcast.nu, Done"
           (spoken (first (elements :p.facts (intro {:numbering  {:type "full" :episode 2} :published nil
                                                     :supplement "https://drpodcast.nu/genstart/feed.xml"})))))
        "and the feed it came from when that isn't its show's own")
    (is (= "Episode 2, 1h 2m, Done"
           (spoken (first (elements :p.facts (episode-ui/intro (assoc-in state [:episodes (:id page) :result :duration] 3720)
                                                               [:h1 "Episode 2"]
                                                               (merge page {:numbering {:type "full" :episode 2} :published nil}))))))
        "its length as the player has it, which the file can tell better than the feed")))

(deftest a-link-past-the-end
  (let [state (episode-page "2h")
        page  (episode-ui/route-page state)]
    (is (= "Play" (spoken (first (elements controls/button (episode-ui/intro state [:h1 "Episode 2"] page)))))
        "starts where the listener left it, as the player does, rather than say it plays from there")))

(deftest the-source-of-an-episode
  (let [rows (into {} (episode-ui/details-rows {:supplement "https://drpodcast.nu/genstart/feed.xml"}))]
    (is (= "drpodcast.nu" (text-of (into [:p] (get rows "Source"))))
        "in the Details, as a link to its site"))
  (is (nil? (seq (keep identity (get (into {} (episode-ui/details-rows {})) "Source"))))
      "and none for an episode of the show's own feed"))

(deftest the-links-that-support-the-show
  (let [rows (into {} (episode-ui/details-rows {:funding [{:url "https://pay.example/1" :content "Give"}
                                                          {:url "https://www.example.org/donate"}
                                                          {:url "javascript:alert(1)" :content "No"}]}))]
    (is (= ["Give" "example.org"] (map text-of (get rows "Support")))
        "in the Details, the links of the web alone, by their text or their host")))

(deftest the-details-of-an-episode
  (let [rows (into {} (episode-ui/details-rows {:link          "https://example.org/?p=2"
                                                :content-links [{:href "https://youtu.be/x" :text "Watch on YouTube"}]
                                                :license       {:content "CC-BY-4.0" :name "Creative Commons Attribution"
                                                                :version "4.0" :url "https://creativecommons.org/licenses/by/4.0/"}
                                                :enclosure     {:url "https://example.org/2.mp3" :length 86000000}}))]
    (is (= "example.org" (text-of (first (get rows "Web page")))))
    (is (= "Watch on YouTube" (text-of (first (get rows "Also on")))))
    (is (= "Creative Commons Attribution 4.0" (text-of (first (get rows "License")))))
    (is (= ["86 MB"] (get rows "File")))
    (is (= [nil] (get (into {} (episode-ui/details-rows {:enclosure {:length 0}})) "File"))
        "a length of 0 says that the feed doesn't know it")))

(deftest the-transcript-on-request
  (let [page  (episode-ui/route-page (episode-page nil))
        doc   {:segments [{:start-time 0.0 :speaker "Adam" :body "Hello."}]}
        open  {:open {[:transcript (:id page)] true}}
        shown #(text-of (episode-ui/transcript open page %))
        closed (episode-ui/transcript {} page nil)
        button #(second (first (elements :button.disclosure %)))]
    (is (= "Transcript" (text-of closed)) "closed, and not read yet")
    (is (= ["false" "transcript-content"] ((juxt :aria-expanded :aria-controls) (button closed)))
        "the button of its heading")
    (is (= [[:store/assoc-in [:open [:transcript (:id page)]] true]]
           (get-in (button closed) [:on :click]))
        "which opens it")
    (is (= [[:store/assoc-in [:open [:transcript (:id page)]] false]]
           (get-in (button (episode-ui/transcript open page nil)) [:on :click]))
        "or closes it")
    (is (= [[:episode/read-transcript (:id page) (:view page)]]
           (-> (elements :p.visually-hidden (episode-ui/transcript open page nil)) first second :replicant/on-mount))
        "and an open one that isn't read reads it as it shows, e.g. after the state forgot it")
    (is (= "TranscriptLoading the transcript…" (shown nil)))
    (is (= "TranscriptLoading the transcript…" (shown {:transcript-status :reading})))
    (is (= "Transcript0:00 Adam: Hello."
           (shown {:transcript-status :read :transcript {:document doc}})))
    (is (= "TranscriptThe transcript couldn't be read."
           (shown {:transcript-status :read :transcript {:error {:message "404"}}})))))

(deftest a-transcript-and-chapters-made-once
  (let [page     (episode-ui/route-page (episode-page nil))
        doc      {:segments [{:start-time 0.0 :speaker "Adam" :body "Hello."}]}
        files    {:transcript-status :read :transcript {:document doc}}
        marks    [{:start-time 0 :title "Intro"}]
        open     {:open {[:transcript (:id page)] true [:chapters (:id page)] true}}
        later    (assoc open :player {:media {:current-time 12}})
        text     #(first (elements :div.transcript (episode-ui/transcript %1 page %2)))
        chapters #(first (elements :ol.chapters (episode-ui/chapters %1 page %2)))]
    (is (identical? (text open files) (text later files))
        "the same transcript at the next render, which Replicant skips")
    (is (identical? (chapters open marks) (chapters later marks)) "and the same chapters")
    (is (not= (text open files)
              (text open (assoc-in files [:transcript :document :segments 0 :body] "Hi."))))))

(deftest a-transcript-in-its-own-language
  (let [page (assoc (episode-ui/route-page (episode-page nil)) :language "de")
        doc  {:segments [{:start-time 0.0 :speaker "Ana" :body "Hola."}]}
        lang #(lang-of :div.transcript
                       (episode-ui/transcript {:open {[:transcript (:id %1)] true}} %1
                                              {:transcript-status :read
                                               :transcript        {:document doc :language %2}}))]
    (is (= "es" (lang page "es")) "the language that its tag names, rather than the feed's")
    (is (= "de" (lang page nil)) "or else the feed's")
    (is (nil? (lang (dissoc page :language) nil)) "and none where neither names one")))

(deftest an-episode-that-isnt-there
  (testing "while the feed is on its way"
    (is (= "Loading the episode…" (text-of (episode-ui/missing (episode-page nil))))))
  (testing "once the whole feed doesn't have it"
    (let [state (assoc (episode-test/loaded true)
                       :route {:name         :route/episode
                               :path-params  {:guid episode-test/g :hash "0000000"}
                               :query-params {:url episode-test/url}})
          x     (episode-ui/missing state)]
      (is (re-find #"isn't in its show's feed" (text-of x)))
      (is (= [(str "/show/" (subs episode-test/g 0 8) "?url=https%3A%2F%2Fexample.org%2Ffeed.xml")]
             (map #(:href (second %)) (elements :a x)))
          "with a link to the show"))))
