(ns dk.simongray.elektrolyt.show.ui-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [dk.simongray.podcast.app.library :as library]
            [dk.simongray.podcast.profile :as profile]
            [dk.simongray.elektrolyt.library.inbox-test :as inbox-test]
            [dk.simongray.elektrolyt.show :as show-model]
            [dk.simongray.elektrolyt.show.ui :as show]
            [dk.simongray.elektrolyt.ui :as ui]
            [dk.simongray.elektrolyt.ui.controls :as controls]
            [dk.simongray.elektrolyt.ui.icons :as icons]
            [dk.simongray.elektrolyt.ui.links :as links]
            [dk.simongray.elektrolyt.ui-test :refer [elements lang-of spoken text-of]]))

(def url
  "The URL of the feed of the show g of the tests."
  "https://example.org/feed.xml")

(defn show-page
  "The state of the Show page of the show g, whose link gives the URL of
  its feed, with the `more` state merged in."
  ([]
   (show-page {}))
  ([more]
   (merge {:route {:name :route/show :path-params {:guid "g"} :query-params {:url url}}}
          more)))

(defn fed
  "The feed of the show g of the tests, titled `title`, with the `more`
  properties and the episodes `items`."
  [title more & items]
  (merge {:rss/title title
          :rss/items (vec (for [[i t] (map-indexed vector items)]
                            {:rss/title t :rss/guid {:content (str (inc i))}}))}
         more))

(deftest the-status-of-the-episodes
  (is (= "Loading episodes…" (show/status-text :loading 20 nil))
      "while the whole feed is fetched, or the cache is read")
  (is (= [[:p.counting {:role "status"} [:span.visually-hidden "Loading episodes…"]]]
         (elements :p.counting (show/content (show-page {:feeds {url {:feed (fed "A Show" {} "One")}}}) [:h1 "A Show"])))
      "on a line that keeps its place then, though only a screen reader hears it")
  (is (= "207 episodes." (show/status-text :done 207 nil)))
  (is (= "207 episodes." (show/status-text :checking 207 nil)) "and while it's fetched again")
  (is (= "The feed couldn't be fetched. Its server answered with an error, 404."
         (show/status-text :failed 0 {:id :fetch/status :status 404 :message "The feed stays as it was."}))
      "in the listener's words, not the library's")
  (is (= "The feed couldn't be fetched." (show/status-text :failed 0 {:id :fetch/other})))
  (is (= "The feed couldn't be fetched. Its server answered with an error, 410. 207 episodes from before."
         (show/status-text :failed 207 {:id :fetch/status :status 410}))
      "with the episodes of the copy kept from before"))

(deftest a-show-that-is-still-on-its-way
  (let [unlinked {:route {:name :route/show :path-params {:guid "g"} :query-params {}}}]
    (is (= "Looking for the show in the Podcast Index…"
           (text-of (show/content (assoc unlinked :requests {[:look-up "g"] {}}) nil))))
    (is (= "Loading the show…" (text-of (show/content (show-page {:requests {[:whole url] {}}}) nil)))
        "rather than say there's no such show")
    (is (= "Loading the show…" (text-of (show/content (show-page {:requests {[:open url] {}}}) nil)))
        "nor while the cache is read")
    (let [x (show/content (show-page {:feeds {url {:error {:id :fetch/unreachable}}}}) nil)]
      (is (= "The feed couldn't be fetched. Its server couldn't be reached."
             (text-of (first (elements :p (elements :div.notice x)))))
          "in a notice")
      (is (= [[[:show/retry "g" url]] "main h1"]
             ((juxt (comp :click :on second) (comp :data-refocus second))
              (first (elements controls/button x))))
          "which fetches it again, and gives the focus to the heading as the button goes"))
    (is (re-find #"isn't in the library"
                 (text-of (show/content (assoc unlinked :feed-urls {"g" {:not-found? true}}) nil))))))

(deftest a-show-that-the-library-keeps
  (let [state  {:route          {:name :route/show :path-params {:guid inbox-test/k} :query-params {}}
                :library        inbox-test/lib
                :feeds          {inbox-test/url {:feed (fed "Old" {} "One") :whole? false}}
                :requests       {[:whole inbox-test/url] {}}
                :episodes-shown {inbox-test/k 20}}
        status (some #(when (= "status" (:role (second %))) (text-of %))
                     (elements :p (show/content state [:h1 "A Show"])))]
    (is (re-find #"^\d+ episodes?\.$" status)
        "lists its episodes from the library, whatever a load of the show before its subscription left")))

(deftest more-episodes-on-request
  (let [rows     (vec (for [i (range 45)] {:guid (str i) :title (str "Episode " i)}))
        page     {:episodes rows :episode-count 45}
        section  (show/episodes (show-page {:episodes-shown {"g" 20}}) page)
        [_ & xs] section
        items    (some #(when (and (vector? %) (= :ol.episodes (first %))) (last %)) xs)
        button   (some #(when (and (vector? %) (= :button (first %))) %) xs)
        [_ {:keys [href]} title] (first (elements :a (first items)))]
    (is (= 20 (count items)))
    (is (= "Episode 0" title))
    (is (re-find #"^/show/g/ep/\w+/episode-0\?url=" href)
        "each title links to the page of its episode, with the URL of the feed")
    (is (= [[:show/more "g" 45]] (get-in button [1 :on :click])))
    (is (= "ol.episodes > li:nth-child(21) :is(h3 a, h3[tabindex])" (get-in button [1 :data-refocus]))
        "which gives the focus to the first episode that it lists, once it goes, by its link or its title")
    (is (nil? (some #(when (and (vector? %) (= :button (first %))) %)
                    (show/episodes (show-page {:episodes-shown {"g" 45}}) page)))
        "no button once they're all listed")))

(deftest an-episode-without-a-guid
  (let [feed  {:rss/title "A Show" :rss/items [{:rss/title "Nameless"}]}
        state (show-page {:feeds {url {:feed feed :whole? true}}})
        [item] (elements :li (elements :ol.episodes (show/content state [:h1 "A Show"])))]
    (is (= 0 (get-in item [1 :replicant/key])) "keyed by its place in the list")
    (is (= "Nameless" (text-of (elements :h3 item))))
    (is (empty? (elements :a item))
        "but not linked, since an item with neither a guid nor an enclosure has no page")
    (is (= -1 (get-in (first (elements :h3 item)) [1 :tabindex]))
        "so its title takes the focus instead")))

(deftest an-episode-beside-its-artwork
  (let [src #(:src (second (first (elements :img (show/episode-row {} "/e" % nil {:artwork "https://example.org/show.jpg"})))))]
    (is (= "https://example.org/episode.jpg" (src {:title "One" :artwork "https://example.org/episode.jpg"})))
    (is (= "https://example.org/show.jpg" (src {:title "One"})) "or the show's, where it has none")))

(deftest an-episode-that-waits-for-the-rest-of-its-feed
  (let [img   #(second (first (elements :img (show/episode-row {} "/e" % nil {}))))
        row   {:title "One" :artwork "https://example.org/episode.jpg"}
        there (img row)
        held  (img (assoc row :waiting? true))]
    (is (str/starts-with? (:srcset there) "/artwork?"))
    (is (str/starts-with? (:src held) "data:")
        "has an img that fetches nothing, so that the feed's request goes first")
    (is (nil? (:srcset held)))
    (is (= (select-keys there [:width :height :alt]) (select-keys held [:width :height :alt]))
        "of the same size, so that the row stays as it is once the artwork comes")))

(deftest an-episode-from-another-feed
  (let [facts #(first (elements :p.facts (show/episode-row {} "/e" % nil {})))]
    (is (= "From drpodcast.nu" (spoken (facts {:title "One" :supplement "https://drpodcast.nu/genstart/feed.xml"}))))
    (is (nil? (facts {:title "One"})) "and no line for one of the show's own without facts")
    (is (= "Trailer" (spoken (facts {:title "One" :type "trailer"})))
        "a trailer says so, since it comes first in the list")
    (is (nil? (facts {:title "One" :type "full"})))))

(deftest the-place-in-a-serial
  (let [items   (vec (for [[g t] [["1" "One"] ["2" "Two"] ["3" "Three"]]]
                       {:rss/title t :rss/guid {:content g} :itunes/duration 1800}))
        feed    {:rss/title "A Serial" :itunes/type "serial" :rss/items items}
        id      #(vector (show-model/feed-id {:feed feed :url url}) %)
        lib     (library/update-profile (library/make "test") profile/mark-all-played [(id "1")])
        state   (show-page {:library lib :feeds {url {:feed feed :whole? true}}})
        x       (show/content state [:h1 "A Serial"])
        order   (fn [x]
                  (some #(when (= [:dt "Order"] (nth % 2 nil)) (nth % 3))
                        (elements :div (elements :aside.details x))))
        words   (fn [lib feed]
                  (spoken (order (show/content (show-page {:library lib :feeds {url {:feed feed :whole? true}}})
                                               [:h1 "A Serial"]))))
        fresh   (library/make "test")
        [one]   (elements :li (elements :ol.episodes x))]
    (is (= "Episode 2 of 3, 1h left" (spoken (order x)))
        "in the Details, the first full episode not yet heard and the time left")
    (is (= "Serial, 3 episodes, 1h 30m" (words fresh feed))
        "before any is heard, how long the show is, with no place in it yet")
    (is (= "Serial, 3 episodes, At least 1h" (words fresh (update-in feed [:rss/items 0] dissoc :itunes/duration)))
        "at least, when a length is missing")
    (is (= "Serial, 3 episodes" (words fresh (update feed :rss/items (partial mapv #(dissoc % :itunes/duration)))))
        "and no length when all are")
    (is (= "3 episodes, All heard"
           (words (library/update-profile lib profile/mark-all-played [(id "2") (id "3")]) feed))
        "once all are heard")
    (is (= "Season 2, Episode 2 of 2, 30m left"
           (let [seasons (update feed :rss/items
                                 (partial mapv #(assoc %2 :itunes/season %1) [1 2 2]))]
             (words (library/update-profile fresh profile/mark-all-played [(id "2")]) seasons)))
        "and within its season, when it has several")
    (is (= "The Sequel, Episode 2 of 2, 30m left"
           (let [seasons (update feed :rss/items
                                 (partial mapv #(assoc %2 :podcast/season {:content %1 :name "The Sequel"}) [1 2 2]))]
             (words (library/update-profile fresh profile/mark-all-played [(id "2")]) seasons)))
        "by the name that the feed gives it")
    (is (= " · " (text-of (elements :span.separator (order x)))) "between middle dots")
    (is (= [[:a {:href (show/episode-href "g" {:guid "2" :title "Two"} url)} "Episode 2 of 3"]]
           (elements :a (order x)))
        "with a link to the episode")
    (is (seq (elements :article.show-episode.played one)) "the one heard in a lighter ink")
    (is (re-find #"Played$" (spoken (elements :p.facts one))) "which says so")
    (is (nil? (order (show/content (show-page {:library lib :feeds {url {:feed (dissoc feed :itunes/type) :whole? true}}})
                                   [:h1 "A Serial"])))
        "and no order in a show that isn't serial")
    (is (= "Serial, from the first episode"
           (text-of (order (show/content (show-page {:library lib :feeds {url {:feed feed :whole? false}}})
                                         [:h1 "A Serial"]))))
        "nor a place before its whole feed has arrived")))

(deftest the-episodes-heard-of-any-show
  (let [items (vec (for [g ["1" "2" "3"]]
                     {:rss/title g :rss/guid {:content g} :itunes/duration 1800}))
        feed  {:rss/title "A Show" :rss/items items}
        id    #(vector (show-model/feed-id {:feed feed :url url}) %)
        lib   (-> (library/make "test")
                  (library/update-profile profile/mark-all-played [(id "1")])
                  (library/update-profile profile/progress (id "2") 600 1800))
        x     (show/content (show-page {:library lib :feeds {url {:feed feed :whole? false}}}) [:h1 "A Show"])
        rows  (elements :li (elements :ol.episodes x))]
    (is (= ["30m, Played" "20m left" "30m"]
           (map #(spoken (elements :p.facts %)) rows))
        "says which are played and what's left of a started one, as it arrives")
    (is (= [true false false] (map #(boolean (seq (elements :article.show-episode.played %))) rows))
        "and has the played one in a lighter ink")))

(deftest the-settings-of-a-show
  (let [items    (vec (for [[g date] [["1" #inst "2026-01-01"] ["2" #inst "2026-01-02"]
                                      ["3" #inst "2026-01-03"] ["4" #inst "2026-01-04"]]]
                        {:rss/title       g
                         :rss/guid        {:content g}
                         :rss/pub-date    date
                         :itunes/duration 1800}))
        feed     {:rss/title "A Show" :rss/items items}
        lib      (library/subscribe (library/make "test") url feed)
        k        (first (keys (:feeds lib)))
        on       (fn [lib more]
                   (merge {:route   {:name :route/show :path-params {:guid k} :query-params {}}
                           :library lib
                           :open    {[:show-settings k] true}}
                          more))
        content  #(show/content % [:h1 "A Show"])
        order    (fn [x]
                   (some (fn [row] (when (= [:dt "Order"] (nth row 2 nil)) (spoken (nth row 3))))
                         (elements :div (elements :aside.details x))))
        titles   (fn [x] (map text-of (elements :h3 (elements :ol.episodes x))))
        settings #(elements :div.setting (elements :section (elements :aside.details %)))
        ordered  (library/update-profile lib profile/configure k {:order :oldest})
        heard    (library/update-profile ordered profile/mark-all-played [[k "1"]])
        hiding   (library/update-profile heard profile/configure k {:hide-later? true})]
    (is (= ["4" "3" "2" "1"] (titles (content (on lib {})))) "an episodic show, newest first")
    (is (nil? (order (content (on lib {})))) "with no order to speak of")
    (is (= 1 (count (settings (content (on lib {}))))) "and a choice of its order alone")
    (is (= ["1" "2" "3" "4"] (titles (content (on ordered {})))) "or from the first, as the listener chooses")
    (is (= "Serial, 4 episodes, 2h" (order (content (on ordered {})))))
    (is (= "Episode 2 of 4, 1h 30m left" (order (content (on heard {}))))
        "which gives it a place")
    (is (= 2 (count (settings (content (on ordered {}))))) "and the switch that hides the later episodes")
    (is (empty? (elements :section (elements :aside.details (content (show-page {:feeds {url {:feed feed :whole? true}}})))))
        "for a show in the library alone")
    (let [x (content (on hiding {}))]
      (is (= ["1" "2"] (titles x)) "whose list stops at the next episode")
      (is (= "Show 2 later episodes" (some #(when (re-find #"later" (text-of %)) (text-of %)) (elements :button x))))
      (is (empty? (filter #(re-find #"^3$" (text-of %)) (elements :h3 x))) "with the later titles out of the page"))
    (is (= ["1" "2" "3" "4"] (titles (content (on hiding {:open {[:later k] true}}))))
        "until the listener asks for them")
    (is (= ["4" "3" "2" "1"]
           (titles (content (on (library/update-profile hiding profile/configure k {:order nil}) {}))))
        "and not in a show that they don't hear in order")))

(deftest later-episodes-past-a-page
  (let [items   (vec (for [i (range 1 46)]
                       {:rss/title (str i) :rss/guid {:content (str i)} :itunes/episode i}))
        lib     (library/subscribe (library/make "test") url
                                   {:rss/title "A Serial" :itunes/type "serial" :rss/items items})
        k       (first (keys (:feeds lib)))
        state   {:route   {:name :route/show :path-params {:guid k} :query-params {}}
                 :library (-> lib
                              (library/update-profile profile/mark-all-played [[k "1"]])
                              (library/update-profile profile/configure k {:hide-later? true}))}
        content #(show/content % [:h1 "A Serial"])
        titles  #(map text-of (elements :h3 (elements :ol.episodes (content %))))
        button  (some #(when (re-find #"later" (text-of %)) %) (elements :button (content state)))
        clicked (reduce (fn [state [_ path v]] (assoc-in state path v))
                        state
                        (get-in button [1 :on :click]))]
    (is (= ["1" "2"] (titles state)))
    (is (= "Show 43 later episodes" (text-of button)))
    (is (= 45 (count (titles clicked))) "which lists all of them, rather than a page")))

(deftest how-often-a-show-publishes
  (let [day (* 24 3600 1000)]
    (is (= ["More than once a day" "About every day" "About every 3 days" "About every week"
            "About every 2 weeks" "About every month" "About every 3 months"]
           (map #(show/cadence-text (* % day)) [0.25 1 3 7 14 30 91])))
    (is (= "Weekly" (show/schedule-text {:update-frequency "Weekly" :cadence (* 3 day)}))
        "the schedule that the show states first")
    (is (= "About every week" (show/schedule-text {:cadence (* 7 day)})))
    (is (nil? (show/schedule-text {:cadence (* 7 day) :complete? true})) "none once it's complete")))

(deftest the-facts-of-a-show
  (is (= ["Audiobook" "Complete" "Explicit" "Made with AI"]
         (show/facts {:categories [["News" "Tech News"] ["Technology"]] :medium "audiobook"
                      :complete? true :explicit? true :ai-content? true}))
      "but not its categories, which are in the Details")
  (is (every? nil? (show/facts {:medium "podcast" :explicit? false})) "no medium for a podcast")
  (let [rows (show/details-rows {:link       "https://www.podcastindex.org/"
                                 :categories [["News" "Tech News"] ["Technology"]]
                                 :serial?    true
                                 :locations  [{:content "Austin, TX" :rel "creator" :osm {:type "R" :id 113314}}
                                              {:content "Birmingham" :rel "subject"}
                                              {:content "Marlow" :rel "Creator"}]
                                 :copyright  "Podcast Index LLC 2026"
                                 :funding    [{:url "https://paypal.me/podcastindex" :content "Value 4 Value"}]}
                                "Serial, from the first episode")]
    (is (= ["Support" "Categories" "Language" "Latest episode" "Schedule" "Order"
            "Made in" "Location" "License" "Copyright"]
           (map first rows))
        "in the order of Apple's Information, with the places by what they are")
    (is (= ["Value 4 Value"] (map text-of (second (first rows))))
        "the links that support the show, by their text")
    (is (= ["Tech News" "Technology"] (second (nth rows 1))))
    (is (= "Austin, TXMarlow" (text-of (second (nth rows 6)))) "two places made in, under one name")
    (is (= "https://www.openstreetmap.org/relation/113314"
           (get-in (vec (first (second (nth rows 6)))) [1 :href]))
        "a place linked to its map")))

(deftest the-line-under-the-title
  (let [page {:author "Podcast Index LLC" :link "https://podcastindex.org/" :explicit? true}
        line (show/byline page "https://feeds.podcastindex.org/pc20.xml")]
    (is (= "Podcast Index LLC, Explicit, Website, Feed" (spoken line)))
    (is (= ["https://podcastindex.org/" "https://feeds.podcastindex.org/pc20.xml"]
           (map #(:href (second %)) (elements :a line)))
        "its author as text, and links to its website and its feed")
    (is (= [links/new-tab-icon icons/rss]
           (map #(:icon (second (first (elements controls/icon %)))) (elements :a line)))
        "the feed's with the feed icon in place of the arrow of a new tab")
    (is (= "Explicit" (spoken (show/byline (dissoc page :author :link) nil)))
        "each where the show has it")))

(deftest the-details-beside-the-episodes
  (let [feed  (fed "A Show" {:rss/link        "https://example.org"
                             :itunes/explicit true
                             :rss/language    "en"
                             :podcast/people  [{:content "Adam" :img "https://example.org/adam.jpg"}]}
                   "One")
        state (show-page {:feeds {url {:feed feed :whole? true}}})
        x     (first (show/content state [:h1 "A Show"]))
        [_ _ main aside] x
        header (first (elements :header.show-intro main))
        [_ bookmark [_ heading line]] (second header)]
    (is (= :article.with-details (first x)) "the show as an article")
    (is (= ["bookmark" [:h1 "A Show"]] [(:class (second bookmark)) heading])
        "its header beginning with its bookmark and heading")
    (is (= ["https://example.org" "https://example.org/feed.xml"] (map #(:href (second %)) (elements :a line)))
        "and its byline below it, which links to its website and its feed")
    (is (= [:aside.details {:aria-labelledby "details"} [:h2.visually-hidden {:id "details"} "Details"]]
           (subvec aside 0 3))
        "the Details last, labelled by their heading")
    (is (= [[:dt "Language"] [:dd "English"]]
           (subvec (first (elements :div aside)) 2))
        "a name and its value in a div of the dl")
    (is (= "PeopleAdam, Host" (text-of (last (elements :div aside))))
        "and the people last, a value for each")
    (let [{:keys [srcset sizes alt]} (second (first (elements :img (last (elements :div aside)))))]
      (is (re-find #"^/artwork\?url=https%3A%2F%2Fexample.org%2Fadam.jpg&w=64 64w" srcset)
          "each with a picture from the server's thumbnails rather than the original")
      (is (= ["(min-width: 120em) 60px, (min-width: 50em) 54px, (min-width: 37.5em) 51px, 48px" ""]
             [sizes alt]))))
  (testing "no Details before the feed has any"
    (let [state (show-page {:searches {"q" {:results [{:guid "g" :url url :title "A Show"}]}}
                            :requests {[:whole url] {}}})
          [_ _ _ aside] (first (show/content state [:h1 "A Show"]))]
      (is (nil? aside)))))

(defn show-in
  "The Show page of a show whose feed names the `language`, with its notes
  and an episode, under its heading."
  [language]
  (let [feed  (fed "Sprogets verden"
                   (cond-> {:rss/description "<p>Et ugentligt program om det danske sprog.</p>"}
                     language (assoc :rss/language language))
                   "Hvorfor siger vi hyggeligt?")
        state (show-page {:feeds {url {:feed feed :whole? true}}})]
    (show/content state (ui/page-heading state))))

(deftest a-show-in-its-own-language
  (let [x (show-in "da")]
    (is (= "da" (lang-of :h1 x)) "its title")
    (is (= "da" (lang-of :div.show-notes x)) "its notes, which the browser hyphenates by it")
    (is (= "da" (lang-of :a (elements :h3 x))) "the titles of its episodes"))
  (let [x (show-in nil)]
    (is (every? nil? (map #(lang-of % x) [:h1 :div.show-notes]))
        "none where the feed names no language, so the page's own applies")
    (is (nil? (lang-of :a (elements :h3 x))))))

(deftest a-subscription-whose-feed-fails
  (let [lib   (library/update-profile (library/make "test") profile/subscribe "g" {:url url :title "Gone"})
        state {:route   {:name :route/show :path-params {:guid "g"} :query-params {}}
               :library lib
               :feeds   {url {:error {:id :fetch/unreachable}}}}
        x     (show/content state [:h1 "Gone"])]
    (is (re-find #"^The feed couldn't be fetched\." (text-of (first (elements :p x)))))
    (is (= ["Try again to fetch the feed" "Unsubscribe from Gone"]
           (map spoken (concat (elements controls/button x) (elements controls/icon-button x))))
        "and the listener can still leave it")
    (is (= "Gone" (ui/page-title state)) "named by the subscription")))

(deftest a-subscribed-show-among-the-cards
  (let [lib          (library/update-profile (library/make "test") profile/subscribe "g" {:url url :title "Kept"})
        x            (show/show-cards {:library lib} [{:guid "g" :title "Kept" :url url}
                                                      {:guid "h" :title "Other" :url "https://example.org/other.xml"}])
        [kept other] (elements :h3 x)]
    (is (= " Kept, subscribed" (spoken kept)) "marked before its title, which a screen reader hears after it")
    (is (= [controls/icon {:icon icons/bookmark-simple-fill :class "bookmark" :title "Subscribed"}]
           (first (second kept)))
        "the filled bookmark among the title's words")
    (is (= "Other" (spoken other)))))

(deftest a-show-that-has-no-page-yet
  (is (= [[:h1 "Show"] [[:p.visually-hidden {:role "status"} "Loading the show…"] show/skeleton-rows]]
         (show/content (show-page {:requests {[:whole url] {}}}) [:h1 "Show"]))
      "its heading, with no article around it, over a status that only a screen reader hears and rows in the place of the episodes")
  (is (= "true" (get-in show/skeleton-rows [1 :aria-hidden])) "which a screen reader skips"))

