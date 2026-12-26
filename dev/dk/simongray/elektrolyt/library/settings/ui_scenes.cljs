(ns dk.simongray.elektrolyt.library.settings.ui-scenes
  "Scenes of the Settings page: the defaults, e-paper, a browser that may
  clear the library, and the status line after an action."
  (:require [dk.simongray.mind-meld :as crdt]
            [dk.simongray.podcast.app.library :as library]
            [dk.simongray.podcast.profile :as profile]
            [dk.simongray.elektrolyt.library.settings :as settings]
            [dk.simongray.elektrolyt.scenes :refer [lib]]
            [dk.simongray.elektrolyt.ui :as ui]
            [portfolio.replicant :refer [defscene]]))

(defn settings-page
  "The state of the Settings page, with the `more` state merged in."
  [more]
  (merge {:route   {:name :route/settings}
          :library lib}
         more))

(defscene the-defaults
  "Every setting as it is until the listener changes it, in a browser that
  keeps the library."
  (ui/page (settings-page {:storage {:supported? true :persisted? true :usage 12345678}})))

(defscene with-e-paper-chosen
  "The Appearance group where this browser shows the app for e-paper: the
  paper's choice alone, since the contrast and the colours don't apply. Choose E-paper in the toolbar's Background menu to see it
  in its greys."
  (ui/page (settings-page {:paper?  true
                           :storage {:supported? true :persisted? true :usage 12345678}})))

(defscene a-browser-that-may-clear-it
  "A browser that may clear the library, with the button that asks it to
  keep the library."
  (ui/page (settings-page {:storage {:supported? true :persisted? false :usage 2345678}})))

(def synced
  "The library as a sync with a phone leaves it, each device with a name."
  (let [named #(library/update-profile %1 crdt/identify {:name %2})
        phone (:profile (named (library/make "phone") "Safari on iPhone"))
        at    (js/Date. 2026 11 25 14 32)]
    (-> (named lib "Firefox on Mac")
        (update :profile #(crdt/acknowledge (profile/merge % phone) [phone] at))
        (assoc :sync {:at at :failures 0}))))

(defscene with-a-sync-folder
  "The Sync group where the server keeps a sync folder, in a browser that
  has synced with a phone."
  (ui/page (settings-page {:server  {:sync-folder? true}
                           :library synced
                           :storage {:supported? true :persisted? true :usage 12345678}})))

(defscene after-a-sync-that-failed
  "The Sync group once a sync that the listener asked for has failed."
  (ui/page (settings-page {:server          {:sync-folder? true}
                           :library         (assoc-in synced [:sync :failures] 1)
                           :settings-status {:group :sync :text "Couldn't sync."}
                           :storage         {:supported? true :persisted? true :usage 12345678}})))

(defscene syncing-through-a-folder
  "The Sync group of a browser that syncs through a picked folder, after
  the browser's permission for the folder has lapsed."
  (ui/page (settings-page {:server    {:sync-folder? true}
                           :can-pick? true
                           :way       {:kind :folder :name "Podcasts" :permission :prompt}
                           :library   synced
                           :storage   {:supported? true :persisted? true :usage 12345678}})))

(defscene choosing-a-webdav-folder
  "The Sync group while the listener sets up a WebDAV folder. The browser
  still syncs through the server's folder until they press Connect."
  (ui/page (settings-page {:server    {:sync-folder? true}
                           :can-pick? true
                           :way-draft {:kind :webdav :url "https://cloud.example/dav/Podcasts/" :username "simon"}
                           :library   synced
                           :storage   {:supported? true :persisted? true :usage 12345678}})))

(defscene syncing-by-hand
  "The Sync group of a browser that syncs by hand, on a server that keeps
  no sync folder."
  (ui/page (settings-page {:way     {:kind :files}
                           :library synced
                           :storage {:supported? true :persisted? true :usage 12345678}})))

(defscene with-sealed-documents
  "The Sync group of a browser that seals its documents with a
  passphrase."
  (ui/page (settings-page {:server    {:sync-folder? true}
                           :can-seal? true
                           :way       {:passphrase "a passphrase"}
                           :library   synced
                           :storage   {:supported? true :persisted? true :usage 12345678}})))

(defscene without-the-passphrase
  "The Sync group of a browser that syncs sealed documents and doesn't
  have their passphrase yet."
  (ui/page (settings-page {:server    {:sync-folder? true}
                           :can-seal? true
                           :seal      :needed
                           :library   synced
                           :storage   {:supported? true :persisted? true :usage 12345678}})))

(defscene a-browser-that-left
  "The Sync group of a browser that stopped syncing, or that another
  device removed."
  (ui/page (settings-page {:server  {:sync-folder? true}
                           :library (library/update-profile synced crdt/retire
                                                            (get-in synced [:profile :device]))
                           :storage {:supported? true :persisted? true :usage 12345678}})))

(defscene after-clearing-the-searches
  "The status line once the cache is cleared."
  (ui/page (settings/cleared
            (settings-page {:storage {:supported? true :persisted? true :usage 12345678}})
            nil)))
