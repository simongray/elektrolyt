(ns dk.simongray.elektrolyt.episode.ui-scenes
  "Scenes of the Episode page, from the start of its show's feed to the
  ways the episode can be missing."
  (:require [dk.simongray.podcast.app.library :as library]
            [dk.simongray.podcast.feed.guid :as guid]
            [dk.simongray.podcast.profile :as profile]
            [dk.simongray.elektrolyt.episode :as episode]
            [dk.simongray.elektrolyt.episode.ui :as episode-ui]
            [dk.simongray.elektrolyt.library.operations :as operations]
            [dk.simongray.elektrolyt.library.played :as played]
            [dk.simongray.elektrolyt.scenes :refer [artwork url]]
            [dk.simongray.elektrolyt.ui :as ui]
            [portfolio.replicant :refer [defscene]]))

(def show-guid
  "The guid of the scenes' show, which its URL gives."
  (guid/from-url url))

(def item
  "The scenes' episode, with show notes whose times play it and a
  transcript."
  {:rss/title       "Episode 275: \"Off The Rails\""
   :rss/guid        {:content "https://example.org/?p=275"}
   :rss/pub-date    (js/Date. 1792000000000)
   :itunes/duration 5994
   :itunes/image    {:href artwork}
   :rss/enclosure   {:url "https://example.org/275.mp3" :type "audio/mpeg"}
   :rss/description (str "<h1>Show notes</h1>"
                         "<p>What is the future of independent podcast apps? "
                         "At 12:34 Adam and Dave disagree, and at 1:02:03 they "
                         "make up.</p><h2>Links</h2>"
                         "<ul><li><a href=\"https://podcastindex.org\">Podcast Index</a></li></ul>")
   :podcast/transcripts [{:url "https://example.org/275.vtt" :type "text/vtt"}]})

(def feed
  "The start of the feed of the scenes' show, with its episode."
  {:rss/title "Podcasting 2.0" :rss/items [item]})

(def hash-275
  "The short hash of the guid of the scenes' episode, which names its page."
  (guid/short-hash "https://example.org/?p=275"))

(defn episode-page
  "The state of the Episode page while its show's whole feed is fetched,
  with `known`, what :feeds has of the feed, if anything, and the `more`
  state merged in."
  ([known]
   (episode-page known {}))
  ([known more]
   (merge {:route    {:name         :route/episode
                      :path-params  {:guid show-guid :hash hash-275}
                      :query-params {:url url}}
           :feeds    (if known {url known} {})
           :requests {[:whole url] {}}}
          more)))

(def from-the-start
  "What :feeds keeps of the feed of the scenes' show once its start is in."
  {:feed feed :whole? false})

(defn id
  "The id of the scenes' episode."
  []
  (:id (episode-ui/route-page (episode-page from-the-start))))

(def read-chapters
  "What the files of the scenes' episode say once they're read: a chapters
  file, one of whose chapters links to a web page."
  {:status :read
   :result {:chapters {:source   :file
                       :document {:chapters [{:start-time 0 :title "Intro"}
                                             {:start-time 418 :title "\"Normal People Won't Do This\" — The Robot's Podcast Suggestions"}
                                             {:start-time 3723 :title "Value for value"
                                              :url "https://podcasting2.org/docs/podcast-namespace/tags/value"}]}}}})

(defscene from-the-start-of-the-feed
  "The episode as soon as the start of its show's feed has it, with its show
  notes, whose times play it from there, and whose headings sit below the
  page's own."
  (ui/page (episode-page from-the-start)))

(defscene with-its-chapters
  "The chapters once the chapters file is read and the listener opened
  them, whose titles link to the web page of a chapter that names one."
  (ui/page (episode-page from-the-start {:episodes {(id) read-chapters}
                                         :open     {[:chapters (id)] true}})))

(defscene from-a-time
  "A link to the episode at a time, e.g. ?t=1m13s."
  (ui/page (assoc-in (episode-page from-the-start) [:route :query-params :t] "1m13s")))

(defscene while-it-plays
  "The episode in the player, with the browser's own controls for now."
  (let [page (episode-ui/route-page (episode-page from-the-start))]
    (ui/page (episode-page from-the-start
                           {:player (assoc (episode/playable page) :playing? true)}))))

(defscene marked-played
  "An episode that the listener heard or marked played: the checkbox at the
  end of its facts is ticked, and unticking it marks it unplayed."
  (ui/page (episode-page from-the-start
                         {:library (library/update-profile (library/make "scenes") profile/mark-all-played [(id)])})))

(def in-a-serial
  "What :feeds keeps of a serial, whose first two episodes come before the
  scenes' episode."
  {:whole? true
   :feed   {:rss/title   "Podcasting 2.0"
            :itunes/type "serial"
            :rss/items   [{:rss/title "Episode 273" :rss/guid {:content "273"} :itunes/episode 273}
                          {:rss/title "Episode 274" :rss/guid {:content "274"} :itunes/episode 274}
                          (assoc item :itunes/episode 275)]}})

(defscene in-a-serial-not-yet-heard
  "An episode of a serial with episodes before it in its season that aren't
  played: a button marks them too, for a listener who heard them elsewhere."
  (ui/page (episode-page in-a-serial {:library (library/make "scenes")})))

(defscene after-mark-so-far
  "The moment after Mark so far: its Undo takes its place, which stays until
  the next change of the marks."
  (let [state (episode-page in-a-serial {:library (library/make "scenes")})
        k     (first (id))]
    (ui/page (operations/changed state (played/marked-up-to state (id) [[k "273"] [k "274"]])))))

(defscene while-it-waits-for-data
  "Pause once the episode has waited half a second for data, with a ring
  in its icon's place, as around the player's Pause."
  (let [page (episode-ui/route-page (episode-page from-the-start))]
    (ui/page (episode-page from-the-start
                           {:player (assoc (episode/playable page)
                                           :media      {:status :buffering :paused false
                                                        :current-time 0 :duration 5994}
                                           :volume     1
                                           :buffering? true)}))))

(def with-details
  "The episode with what it says of itself: its number, its people with a
  guest among them, the place that it's about, where else to watch it, and
  the size of its file."
  (assoc item
         :podcast/episode       {:content 275}
         :itunes/explicit       true
         :podcast/people        [{:content "Adam Curry" :role "host"
                                  :img "https://feeds.podcastindex.org/adam_avatar.jpg"}
                                 {:content "Dave Jones" :role "host"
                                  :img "https://feeds.podcastindex.org/dave_avatar.jpg"}
                                 {:content "Sam Sethi" :role "guest"}]
         :podcast/locations     [{:content "Birmingham Civil Rights Museum" :rel "subject"
                                  :geo {:lat 33.5159981 :lon -86.8146098}}]
         :podcast/content-links [{:href "https://www.youtube.com/watch?v=pc20" :content "Watch on YouTube"}]
         :podcast/funding       [{:url "https://paypal.me/podcastindex" :content "Support us with Value 4 Value"}]
         :rss/enclosure         {:url "https://example.org/275.mp3" :type "audio/mpeg" :length 95904000}))

(defscene with-its-details
  "An episode that says much of itself: its number and Explicit with its
  date, and its Details beside the show notes, or below them on a phone,
  with the links that support the show."
  (ui/page (episode-page {:feed (assoc feed :rss/items [with-details]) :whole? false})))

(def german
  "The start of a feed in German, with the scenes' episode in German."
  {:rss/title    "Wortschatz"
   :rss/language "de"
   :rss/items    [(assoc item
                         :rss/title       "Folge 275: Die Rechtschreibreform"
                         :rss/description (str "<p>In dieser Folge geht es um die Rechtschreibreform, "
                                               "um die Silbentrennung und darum, warum zusammengesetzte "
                                               "Wörter wie Donaudampfschifffahrtsgesellschaftskapitän im "
                                               "Deutschen so lang werden können. Ab 12:34 streiten wir "
                                               "über das Eszett.</p>"))]})

(defscene in-another-language
  "An episode whose show's feed is in German: its title, its show's title
  and its notes have the feed's language, so that the browser hyphenates
  them by German rules and a screen reader reads them in German, while
  the app's own words stay English."
  (ui/page (episode-page {:feed german :whole? false})))

(defn with-notes
  "What :feeds keeps of the feed of the scenes' show when its episode has
  the `notes`."
  [notes]
  {:feed (assoc feed :rss/items [(assoc item :rss/description notes)]) :whole? false})

(def plain-notes
  "Show notes in plain text with one newline after each line: prose,
  credits and numbered questions."
  (str "For more than a hundred years a ferry has sailed between the two "
       "islands. Now a bridge is to take its place, and the islanders are "
       "split.\n"
       "We join one of the last crossings and meet the skipper, who has "
       "stood at the helm for 31 years. Her story starts at 12:34.\n"
       "Host: Mette Friis.\n"
       "Producer: Anders Lund.\n"
       "This week's questions:\n"
       "1. Who owns the view from the berth, now that the harbour is to be a "
       "car park for the cars that used to queue there?\n"
       "2. What becomes of a place once it's easy to get to?\n"
       "3. Is a bridge a road or a building?"))

(defscene with-notes-in-plain-text
  "An episode whose notes are plain text with one newline after each line.
  The long lines are paragraphs, the short ones in a row stay a run of
  lines, set off from the prose, and the numbered ones are a list."
  (ui/page (episode-page (with-notes plain-notes))))

(def plain-links
  "Show notes in plain text with bullets, bare addresses and a line of
  dashes."
  (str "This week we talk to a lighthouse keeper about fog, radio and forty "
       "winters alone on the rock.\n\n"
       "In this episode:\n"
       "- Why the lamp still turns by clockwork\n"
       "- The storm that took the boathouse, and the winter it took to build "
       "a new one from what washed ashore\n"
       "- What the radio is for now\n\n"
       "Read the full story at https://example.org/stories/lighthouse (or "
       "the short one: https://example.org/short).\n"
       "More from the show: www.example.org/more.\n"
       "Write to us: letters@example.org\n\n"
       "----------------------------------------\n"
       "Music by The Example Band, used with permission."))

(defscene with-bare-addresses-in-its-notes
  "Notes in plain text with bullets, a line of dashes and bare addresses:
  a list, a rule, and links that say where they leave the app to, without
  the full stop or the bracket after an address."
  (ui/page (episode-page (with-notes plain-links))))

(defscene with-one-link-in-its-notes
  "Notes that are text with one link in them and no other tag, like DR's
  previews: they're read by their lines, like plain text."
  (ui/page (episode-page (with-notes (str "Two men on a veranda make a deal that changes everything. One "
                                          "of them knows it, and the other still thinks he's on holiday.\n"
                                          "Host: Mette Friis.\n"
                                          "Hear the whole episode in "
                                          "<a href=\"https://example.org/app\">the app</a>.")))))

(def spanish-transcript
  "The reference to a transcript in Spanish, which the podcast namespace's
  transcript tag names."
  {:url "https://example.org/275.es.vtt" :type "text/vtt" :language "es"})

(def read-spanish-transcript
  "What the files of the scenes' episode say once its transcript in Spanish
  is read."
  {:transcript-status :read
   :transcript        (assoc spanish-transcript
                             :document {:segments [{:start-time 0 :end-time 9 :speaker "Adam Curry"
                                                    :body "Bienvenidos a Podcasting 2.0. Hoy hablamos del futuro de las aplicaciones independientes de pódcast."}
                                                   {:start-time 9 :end-time 21 :speaker "Dave Jones"
                                                    :body "Y de la interoperabilidad, que es extraordinariamente importante para la descentralización."}
                                                   {:start-time 754 :end-time 760 :speaker "Adam Curry"
                                                    :body "Aquí, desafortunadamente, no estamos de acuerdo."}]})})

(defscene with-a-transcript-in-another-language
  "An episode of a show in English whose transcript is in Spanish: once
  it's shown, the transcript has the language that its tag names, so that
  a screen reader reads it in Spanish, while the show notes have the
  feed's."
  (ui/page (episode-page {:feed   (assoc feed
                                         :rss/language "en"
                                         :rss/items [(assoc item :podcast/transcripts [spanish-transcript])])
                          :whole? false}
                         {:episodes {(id) read-spanish-transcript}
                          :open     {[:transcript (id)] true}})))

(defscene while-its-feed-loads
  "A link to an episode beyond the start of the feed, while the whole feed
  is fetched."
  (ui/page (episode-page nil)))

(defscene an-episode-the-feed-has-dropped
  "A link to an episode that the whole feed doesn't have any more."
  (ui/page (assoc-in (episode-page {:feed feed :whole? true} {:requests {}})
                     [:route :path-params :hash] "0000000")))
