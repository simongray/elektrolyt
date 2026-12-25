(ns dk.simongray.elektrolyt.library.settings.ui-test
  (:require [clojure.test :refer [deftest is testing]]
            [dk.simongray.elektrolyt.library.devices-test :as devices-test]
            [dk.simongray.elektrolyt.library.inbox-test :as inbox-test]
            [dk.simongray.elektrolyt.library.settings :as settings]
            [dk.simongray.elektrolyt.library.settings.ui :as settings-ui]
            [dk.simongray.elektrolyt.ui.controls :as controls]
            [dk.simongray.elektrolyt.ui-test :refer [elements nodes text-of]]))

(defn by-id
  "The element of the Hiccup `x` with the `tag` and the `id`."
  [x tag id]
  (some #(when (= id (:id (second %))) %) (elements tag x)))

(defn chosen
  "The value of the option that the select `id` of the Hiccup `x` has
  selected."
  [x id]
  (some #(when (:selected (second %)) (:value (second %)))
        (elements :option (by-id x :select id))))

(defn ids
  "The ids of the elements of the Hiccup `x`, in their order."
  [x]
  (keep #(when (and (vector? %) (map? (second %))) (:id (second %))) (nodes x)))

(deftest every-id-once
  (let [found (ids (settings-ui/content {:library inbox-test/lib}))]
    (is (= (count found) (count (distinct found)))
        "so that each label names its own control, e.g. Contrast, apart from the heading of its group")))

(deftest the-sync-group
  (let [state  {:library inbox-test/lib :server {:sync-folder? true}}
        at     #?(:clj (java.util.Date. 1000000) :cljs (js/Date. 1000000))
        synced #(assoc-in state [:library :sync] {:at at :failures %})
        hint   #(text-of (by-id (settings-ui/syncing %) :p "sync-now-hint"))]
    (is (nil? (settings-ui/syncing {:library inbox-test/lib}))
        "is there only where this browser has a way to sync")
    (is (re-find #"^Each browser that opens the app here "
                 (text-of (by-id (settings-ui/syncing state) :p "sync-way-hint")))
        "with a row for the way, e.g. the folder that the server keeps")
    (is (= ["Subscriptions" "Sync" "This browser"]
           (take-last 3 (map text-of (elements :h2 (settings-ui/content state)))))
        "after the subscriptions, which it carries")
    (is (= "This browser hasn't synced yet." (hint state)))
    (is (re-find #"^This browser last synced on .+ at .+\.$" (hint (synced 0))))
    (is (re-find #"^This browser couldn't sync on .+ at .+\. It tries again by itself\.$"
                 (hint (synced 1))))
    (is (= 1 (count (elements :time (settings-ui/syncing (synced 0)))))
        "with the time in a time element")
    (testing "a sync that the listener asked for says how it stands in the group's status line"
      (is (= "Syncing…"
             (text-of (elements :p.settings-status
                                (settings-ui/syncing
                                 (assoc state :settings-status {:group :sync :text "Syncing…"})))))))))

(deftest the-devices-of-the-sync-group
  (let [both  (devices-test/synced devices-test/mac devices-test/phone 3000)
        state {:library both :server {:sync-folder? true}}
        ahead (update state :library devices-test/after [:settings/prefer {:skip-back 15}] 4000)
        left  (update state :library devices-test/after [:devices/retire "mac"] 4000)
        group settings-ui/syncing
        hint  #(text-of (by-id (group %) :p "device-phone-hint"))]
    (is (= "Firefox on Mac" (:value (second (by-id (group state) :input "device-name"))))
        "this browser's name, for the listener to change")
    (is (= ["Sync now" "Remove Safari on iPhone"]
           (map text-of (elements controls/button (group state))))
        "the others with a button that removes each")
    (is (= ["Stop syncing"] (map text-of (elements :button (group state))))
        "and then the button that stops this one")
    (is (re-find #"^Last active on .+ at .+\. $" (hint state)))
    (is (re-find #"\. It hasn't caught up with this browser\.$" (hint ahead)))
    (testing "a browser that has left has the button that syncs it again alone"
      (is (= ["Sync again"] (map text-of (elements :button (group left)))))
      (is (empty? (elements controls/button (group left))))
      (is (empty? (elements :input (group left)))))))

(deftest e-paper-has-the-paper's-choice-alone
  (let [x (settings-ui/appearance {:library inbox-test/lib :paper? true})]
    (is (= "paper" (chosen x "paper")))
    (is (= ["paper"] (keep (comp :id second) (concat (elements :select x) (elements :input x))))
        "without the contrast and the colours, which it has none of")))

(deftest the-settings-page
  (let [x (settings-ui/content {:library inbox-test/lib})]
    (is (= ["Appearance" "Playback" "Recommendations" "Search" "Special settings" "Subscriptions" "This browser"]
           (map text-of (elements :h2 (elements :legend x))))
        "each group a fieldset, its heading in its legend")
    (is (= [["appearance" -1] ["playback" -1] ["recommendations" -1] ["search" -1]
            ["special" -1] ["subscriptions" -1] ["this-browser" -1]]
           (map #((juxt :id :tabindex) (second %)) (elements :h2 x)))
        "which a link to the group names, and which takes the focus")
    (is (= "/settings#search" (settings-ui/group-href :search)))
    (testing "the preferences as they are, the defaults at first"
      (is (= "15" (chosen x "skip-back")))
      (is (= "30" (chosen x "skip-forward")))
      (is (= "1" (chosen x "speed")))
      (is (= "chapters" (chosen x "track-buttons")))
      (is (= "auto" (chosen x "paper")) "the device's colours")
      (is (= "auto" (chosen x "contrast")) "and its contrast")
      (is (true? (:checked (second (by-id x :input "artwork-colours")))) "and the artwork's colours")
      (is (= "opposite" (chosen x "player-colour")) "with the player opposite the artwork")
      (is (= "pages" (chosen x "navigation-colours")) "and a colour for each page"))
    (testing "each change applied at once"
      (is (= [[:settings/appear [:event/target-keyword]]]
             (get-in (by-id x :select "paper") [1 :on :change]))
          "the paper by an action of its own, since e-paper stays in this browser")
      (is (= [[:settings/prefer ::settings/contrast [:event/target-keyword]]]
             (get-in (by-id x :select "contrast") [1 :on :change])))
      (is (= [[:settings/prefer ::settings/artwork-colors? [:event/target-checked]]]
             (get-in (by-id x :input "artwork-colours") [1 :on :change])))
      (is (= [[:settings/prefer ::settings/player-color [:event/target-keyword]]]
             (get-in (by-id x :select "player-colour") [1 :on :change])))
      (is (= [[:settings/prefer ::settings/navigation-palette [:event/target-keyword]]]
             (get-in (by-id x :select "navigation-colours") [1 :on :change])))
      (is (= [[:settings/prefer :skip-back [:event/target-number]]]
             (get-in (by-id x :select "skip-back") [1 :on :change]))))
    (let [[_ attrs] (by-id x :input "continuous")]
      (is (= ["checkbox" "switch" false] ((juxt :type :role :checked) attrs))
          "continuous play, a switch")
      (is (= [[:settings/prefer :continuous? [:event/target-checked]]] (get-in attrs [:on :change]))))
    (let [[_ attrs] (by-id x :input "alternative-feeds")]
      (is (= ["switch" true] ((juxt :role :checked) attrs)) "drpodcast.nu's episodes, on at first")
      (is (= [[:settings/prefer ::settings/alternative-feeds? [:event/target-checked]]] (get-in attrs [:on :change]))))
    (is (= 2 (count (filter #(= "status" (:role (second %))) (elements :p.settings-status x))))
        "a status line under the rows of each group that has buttons")))

(deftest a-failure-on-settings
  (let [x (settings-ui/status {:settings-status {:group :subscriptions :error? true :text "No OPML."}}
                              :subscriptions)]
    (is (= [nil] (map #(nth % 2 nil) (elements :p.settings-status x)))
        "leaves the status line empty, though it stays for the next outcome")
    (is (= "No OPML." (text-of (first (elements :p (elements :div.notice x))))) "for a notice")
    (is (= [[[:store/assoc :settings-status nil]] "#subscriptions"]
           ((juxt (comp :click :on second) (comp :data-refocus second))
            (first (elements controls/icon-button x))))
        "which the listener can dismiss, and then the group's heading has the focus")))

(deftest the-directories-of-a-search
  (let [x    (settings-ui/search-directories {:library inbox-test/lib})
        rows (elements :li.setting x)]
    (is (= ["Podcast Index" "Apple Podcasts" "fyyd" "gpodder.net"] (map text-of (elements :label x)))
        "those that a search asks, in their order, then the others")
    (is (= [true true true false] (map #(:checked (second (by-id % :input (:id (second (first (elements :input %))))))) rows)))
    (is (re-find #"This server doesn't sign" (text-of (first rows)))
        "the Podcast Index says where the server can't search it")
    (testing "the rows that a search asks move, as those of the queue do"
      (is (= "true" (:aria-disabled (second (by-id x controls/icon-button "directory-podcastindex-up")))) "no way up from the top")
      (is (= [[:settings/move-source :apple 3] [:page/focus "directory-apple-down"]]
             (get-in (by-id x controls/icon-button "directory-apple-down") [1 :on :click])))
      (is (= "Move down Apple Podcasts" (text-of (by-id x controls/icon-button "directory-apple-down")))
          "named by the row, though it shows an arrow alone")
      (is (empty? (elements controls/icon-button (last rows))) "but not those that it leaves out"))
    (is (= "switch" (:role (second (by-id x :input "directory-gpodder")))) "each with a switch")
    (is (= [[:settings/search-source :gpodder [:event/target-checked]] [:page/focus "directory-gpodder"]]
           (get-in (by-id x :input "directory-gpodder") [1 :on :change])))))

(deftest how-this-browser-keeps-the-library
  (let [shown #(text-of (settings-ui/this-browser {:storage %}))]
    (is (re-find #"Asking the browser" (shown nil)))
    (is (re-find #"may clear the library.*Ask the browser to keep it"
                 (shown {:supported? true :persisted? false :usage 1234567})))
    (is (re-find #"keeps the library until you clear.*1\.2 MB"
                 (shown {:supported? true :persisted? true :usage 1234567})))
    (is (re-find #"doesn't say" (shown {:supported? false}))))
  (let [button (->> (elements controls/button (settings-ui/this-browser {:storage nil}))
                    (some #(when (= [[:cache/clear]] (get-in % [1 :on :click])) %)))]
    (is (= "Clear the searches and shows" (text-of button))
        "and a button that clears what the cache keeps")))

(deftest the-columns-of-the-settings-page
  (let [[_ left right] (settings-ui/content {:library inbox-test/lib})
        headings       #(map text-of (elements :h2 %))]
    (is (= ["Appearance" "Playback" "Recommendations"] (headings left))
        "how the app looks and plays on the left")
    (is (= ["Search" "Special settings" "Subscriptions" "This browser"] (headings right))
        "and where shows come from and where they're kept on the right")))
