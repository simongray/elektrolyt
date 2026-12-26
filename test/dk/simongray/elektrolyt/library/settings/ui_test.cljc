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
    (is (re-find #"^A folder that the app's server keeps\. "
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

(deftest the-way-of-the-sync-group
  (let [state   {:library inbox-test/lib :server {:sync-folder? true} :can-pick? true}
        group   settings-ui/syncing
        options #(map (comp :value second) (elements :option (by-id (group %) :select "sync-way")))
        folder  {:kind :folder :name "Podcasts" :permission :granted}
        webdav  {:kind :webdav :url "https://dav.example/p/" :username "simon" :password "kept"}]
    (testing "a choice of the kinds that this browser can sync"
      (is (= ["server" "folder" "webdav" "files"] (options state)))
      (is (= "server" (chosen (group state) "sync-way")) "at the server's folder, where it keeps one")
      (is (= ["server" "webdav" "files"] (options (dissoc state :can-pick?)))
          "without a folder where the browser can't pick one")
      (is (= ["none" "webdav" "files"] (options {:library inbox-test/lib})))
      (is (= "none" (chosen (group {:library inbox-test/lib}) "sync-way"))
          "and at nothing on a server that keeps no folder")
      (is (= [[:ways/kind [:event/target-keyword]]]
             (get-in (by-id (group state) :select "sync-way") [1 :on :change])))
      (is (re-find #"keeps for alice@example\.com"
                   (text-of (by-id (group (assoc-in state [:server :listener] "alice@example.com"))
                                   :p "sync-way-hint")))
          "by the listener's name, where the server keeps a folder each"))
    (testing "a saved way that couldn't be read is in the menu, with nothing to seal or sync"
      (let [x (group (assoc state :way {:kind :unread} :can-seal? true))]
        (is (= "unread" (chosen x "sync-way")))
        (is (= "unread" (first (options (assoc state :way {:kind :unread})))))
        (is (re-find #"couldn't read how it syncs" (text-of (by-id x :p "sync-way-hint"))))
        (is (nil? (by-id x :input "sync-passphrase")))
        (is (nil? (by-id x :p "sync-now-hint")))))
    (testing "a browser without a way has the choice alone"
      (is (empty? (elements :button (group {:library inbox-test/lib}))))
      (is (nil? (by-id (group {:library inbox-test/lib}) :input "device-name"))))
    (testing "a folder, by its name, with the button that picks another"
      (let [x (group (assoc state :way folder))]
        (is (= "folder" (chosen x "sync-way")))
        (is (= "Podcasts" (text-of (by-id x :p "sync-folder-hint"))))
        (is (= ["Choose another" "Stop syncing"] (map text-of (elements :button x))))))
    (testing "whose permission lapsed, with the button that asks for it again, and no sync meanwhile"
      (let [x (group (assoc state :way (assoc folder :permission :prompt)))]
        (is (= "The browser needs your permission for Podcasts again."
               (text-of (by-id x :p "sync-folder-hint"))))
        (is (= ["Allow" "Choose another"] (map text-of (elements :button x))))
        (is (nil? (by-id x :p "sync-now-hint")))))
    (testing "a kind that the listener is choosing asks for what it needs, while the browser syncs as before"
      (let [x (group (assoc state :way-draft {:kind :folder}))]
        (is (= "folder" (chosen x "sync-way")))
        (is (= "None chosen yet." (text-of (by-id x :p "sync-folder-hint"))))
        (is (some #{"Choose a folder"} (map text-of (elements :button x))))
        (is (some? (by-id x :p "sync-now-hint"))))
      (let [x (group (assoc state :way-draft {:kind :webdav :url "https://dav.example/p/"}))]
        (is (= ["sync-address" "sync-username" "sync-password"]
               (keep (comp #{"sync-address" "sync-username" "sync-password"} :id second) (elements :input x))))
        (is (= "https://dav.example/p/" (:value (second (by-id x :input "sync-address")))))
        (is (nil? (:aria-describedby (second (by-id x :input "sync-username"))))
            "a field without a hint is described by none")
        (is (= [[:ways/connect]]
               (some #(when (= "Connect" (text-of %)) (get-in % [1 :on :click])) (elements :button x))))))
    (testing "a WebDAV folder that the browser keeps, by its address and its user, never its password"
      (let [x (group (assoc state :way webdav))]
        (is (= ["https://dav.example/p/" "simon" ""]
               (map #(:value (second (by-id x :input %))) ["sync-address" "sync-username" "sync-password"])))
        (is (= "password" (:type (second (by-id x :input "sync-password")))))
        (is (= "typed" (:value (second (by-id (group (assoc state :way webdav :way-draft {:username "typed"}))
                                              :input "sync-username"))))
            "with what the listener has typed over it")))
    (testing "by hand, a button that saves this browser's document and an input that loads the folder"
      (let [x (group (assoc state :way {:kind :files}))]
        (is (= [[:ways/save]] (get-in (first (elements controls/button x)) [1 :on :click])))
        (is (= [true true [[:ways/load]]]
               ((juxt :webkitdirectory :multiple (comp :change :on))
                (second (by-id x :input.visually-hidden "sync-load")))))
        (is (nil? (by-id x :p "sync-now-hint")) "and no sync that runs by itself")
        (is (some? (by-id x :input "device-name")) "but its name among the devices")))))

(deftest other-apps-in-the-sync-group
  (let [state {:library inbox-test/lib :server {:sync-folder? true :gpodder? true}}
        hint  #(by-id (settings-ui/syncing %) :p "sync-gpodder-hint")]
    (is (re-find #"AntennaPod" (text-of (hint state)))
        "where the server serves the gpodder API over the folder that the browser syncs through")
    (is (nil? (hint (assoc-in state [:server :gpodder?] false))))
    (is (nil? (hint (assoc state :way {:kind :files}))) "not for another way to sync")
    (is (nil? (hint (assoc state :way {:passphrase "secret"})))
        "nor for sealed documents, which the server can't read")))

(deftest sealing-in-the-sync-group
  (let [state   {:library inbox-test/lib :server {:sync-folder? true} :can-seal? true}
        group   settings-ui/syncing
        buttons #(map text-of (elements :button (group %)))
        hint    #(text-of (by-id (group %) :p "sync-passphrase-hint"))]
    (testing "a passphrase field and a Seal button, where the page can seal"
      (is (= "password" (:type (second (by-id (group state) :input "sync-passphrase")))))
      (is (= [[:ways/draft :passphrase [:event/target-value]]]
             (get-in (by-id (group state) :input "sync-passphrase") [1 :on :change])))
      (is (some #{"Seal"} (buttons state)))
      (is (re-find #"nobody can recover it" (hint state))))
    (testing "nothing on a page that can't seal, e.g. over plain HTTP"
      (is (nil? (by-id (group (dissoc state :can-seal?)) :input "sync-passphrase")))
      (is (not-any? #{"Seal" "Unseal"} (buttons (dissoc state :can-seal?)))))
    (testing "an Unseal button once the browser has a passphrase, which is never shown"
      (let [sealed (assoc state :way {:passphrase "secret"})]
        (is (some #{"Unseal"} (buttons sealed)))
        (is (nil? (by-id (group sealed) :input "sync-passphrase")))
        (is (not (re-find #"secret" (pr-str (group sealed)))))))
    (testing "documents that the browser can't read ask for their passphrase"
      (is (re-find #"Enter their passphrase" (hint (assoc state :seal :needed))))
      (let [wrong (assoc state :way {:passphrase "secret"} :seal :wrong)]
        (is (re-find #"doesn't open your other devices' documents" (hint wrong)))
        (is (= ["Seal" "Unseal"] (filter #{"Seal" "Unseal"} (buttons wrong)))
            "with the field again, and a way out of sealing"))
      (is (re-find #"isn't served over HTTPS"
                   (text-of (by-id (group (assoc state :can-seal? false :seal :needed))
                                   :p "sync-seal-hint")))
          "or say why the page can't open them"))
    (testing "no rows while a kind is still being set up, or without a way"
      (is (nil? (by-id (group (assoc state :way-draft {:kind :webdav})) :input "sync-passphrase")))
      (is (nil? (by-id (group {:library inbox-test/lib :can-seal? true}) :input "sync-passphrase"))))
    (testing "by hand, the Seal button has no hint about the folder's subscription list"
      (let [x (group (assoc state :way {:kind :files}))]
        (is (some? (by-id x :input "sync-passphrase")))
        (is (nil? (by-id x :p "sync-seal-hint")))))))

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
    (is (= ["Sync now"]
           (map text-of (elements controls/button
                                  (group (assoc-in state [:server :own-devices] #{"phone"})))))
        "but no button that removes a device of the server's own")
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
    (is (= ["Appearance" "Playback" "Recommendations" "Search" "Special settings" "Subscriptions" "Sync"
            "This browser"]
           (map text-of (elements :h2 (elements :legend x))))
        "each group a fieldset, its heading in its legend")
    (is (= [["appearance" -1] ["playback" -1] ["recommendations" -1] ["search" -1]
            ["special" -1] ["subscriptions" -1] ["sync" -1] ["this-browser" -1]]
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
    (is (= 3 (count (filter #(= "status" (:role (second %))) (elements :p.settings-status x))))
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
    (is (= ["Search" "Special settings" "Subscriptions" "Sync" "This browser"] (headings right))
        "and where shows come from and where they're kept on the right")))
