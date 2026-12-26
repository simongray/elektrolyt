(ns dk.simongray.elektrolyt.server.device
  "The server as one of the listener's devices, with podcast-clj's
  app.device: a library that syncs through the sync folder and keeps the
  listener's feeds current, and the gpodder API over the same folder, so
  that AntennaPod and similar apps share the subscriptions and the play
  progress.

  The gpodder API names an episode by the URL of its media file, which
  only a device that has fetched the feeds can do, so the two come
  together. Each sync folder has a device of its own, i.e. each listener
  where the server tells them apart. A device saves the slim part of its
  feeds to a data folder, and holds no feed in memory between its steps.
  https://gpoddernet.readthedocs.io/en/latest/api/index.html"
  (:require [clojure.java.io :as io]
            [dk.simongray.like-minded.store.folder :as folder]
            [dk.simongray.podcast.app.device :as device]
            [dk.simongray.podcast.app.library :as library]
            [dk.simongray.podcast.util.ring :as ring]
            [taoensso.telemere :as tel])
  (:import [java.io File]
           [java.util.concurrent Executors ScheduledExecutorService TimeUnit]))

(def step-seconds
  "How often each device syncs and checks which feeds are due."
  60)

(defn registry
  "The devices of the sync folders in `sync-dir`, which save their feeds
  below `data-dir`: a map of both folders and an atom of the devices made
  so far, by the name of each one's folder."
  [sync-dir data-dir]
  {:sync-dir sync-dir
   :data-dir data-dir
   :devices  (atom {})})

(defn- restored
  "The server's library with what its device saved to `data-store`, with
  what didn't read logged."
  [data-store]
  (let [{:keys [library report]}
        (device/restore! (device/make {:id "elektrolyt-server" :name "Elektrolyt's server"})
                         data-store)]
    (doseq [problem report]
      (tel/log! {:level :warn :id :device/restore-failed :data {:problem problem}}
                "The server's saved library couldn't be read, so its feeds are fetched again"))
    library))

;; The server has no login, so the gpodder API lets in whoever reaches
;; it, like the sync folder does
(defn device!
  "The device of the sync folder named `folder` in `registry`, or of the
  registry's own sync folder with the empty string. It's made at the first
  call, with its library restored from its data folder: a map of the :lib
  atom, the :sync-store, the :data-store and the :gpodder handler."
  [{:keys [sync-dir data-dir devices] :as registry} folder]
  (or (get @devices folder)
      (locking devices
        (or (get @devices folder)
            (let [sync-store (folder/store (str (io/file sync-dir folder)))
                  data-store (folder/store (str (io/file data-dir folder)))
                  lib        (atom (restored data-store))
                  problem    #(tel/log! {:level :warn :id :device/book-failed :data {:problem %}}
                                        "The book of the gpodder API didn't read or save")
                  gpodder    (device/gpodder-handler
                              sync-store
                              #(deref lib)
                              (constantly true)
                              {:data-store    data-store
                               :id            "elektrolyt-server-gpodder"
                               :name          "Elektrolyt's server, for gpodder apps"
                               :on-problem-fn problem})
                  made       {:lib        lib
                              :sync-store sync-store
                              :data-store data-store
                              :gpodder    gpodder}]
              (swap! devices assoc folder made)
              made)))))

(defn step!
  "Run a step of the device of `folder` in `registry` with the `opts` of
  app.device's step!: sync, fetch the feeds that are due, save the library
  if its feeds changed, and let the feeds go from memory. It logs what
  went wrong, and returns the library."
  ([registry folder]
   (step! registry folder {}))
  ([registry folder opts]
   (let [{:keys [lib sync-store data-store]} (device! registry folder)
         before  (select-keys @lib device/saved-keys)
         stepped (device/step! @lib (library/backend sync-store)
                               (assoc opts :store data-store))
         ;; a merge keeps the atom's own skeletons, so they're taken again
         ;; from the feeds that the step fetched
         library (swap! lib #(device/remembered (library/merge % (:library stepped))))]
     (doseq [{:keys [id] :as problem} (:report stepped)
             :when (or (= :sync/backend-failed id)
                       (not= "sync" (some-> id namespace)))]
       (tel/log! {:level :warn :id :device/step-problem :data {:folder folder :problem problem}}
                 "The server's device couldn't sync or fetch a feed"))
     (when (not= before (select-keys library device/saved-keys))
       (when-let [error (:error (device/save! library data-store))]
         (tel/log! {:level :warn :id :device/save-failed :data {:problem error}}
                   "The server's library couldn't be saved")))
     (let [{:keys [library report]} (library/unload! @lib data-store :all)]
       (doseq [problem report]
         (tel/log! {:level :warn :id :device/unload-failed :data {:problem problem}}
                   "The server's feeds couldn't be let go"))
       (swap! lib library/merge library)))))

(defn folders
  "The names of the sync folders in `registry` that have a device: the
  listeners' folders with `listeners?`, and else the registry's own, as
  the empty string."
  [{:keys [sync-dir] :as registry} listeners?]
  (if listeners?
    (for [^File file (.listFiles (io/file sync-dir))
          :when (.isDirectory file)]
      (.getName file))
    [""]))

(defn start!
  "Run a step of each device in `registry` now and every step-seconds
  after, for the listeners' folders with `listeners?`. Returns the
  executor that runs the steps."
  [registry listeners?]
  (let [steps (fn []
                (doseq [folder (folders registry listeners?)]
                  (try
                    (step! registry folder)
                    ;; the executor runs no more steps after one that throws
                    (catch Throwable e
                      (tel/log! {:level :error :id :device/step-failed :error e
                                 :data  {:folder folder}}
                                "A step of the server's device failed")))))]
    (doto (Executors/newSingleThreadScheduledExecutor)
      (.scheduleWithFixedDelay ^Runnable steps 0 step-seconds TimeUnit/SECONDS))))

(defn stop!
  "Stop the steps that `executor` runs."
  [^ScheduledExecutorService executor]
  (.shutdownNow executor)
  nil)

(defn gpodder-handler
  "A Ring handler of the gpodder API over the devices in `registry`. The
  function `folder-fn` returns the name of the sync folder that a request
  is for, or nil to refuse it."
  [registry folder-fn]
  (fn [request]
    (if-let [folder (folder-fn request)]
      ((:gpodder (device! registry folder)) request)
      (ring/text-response 403 "The server doesn't know whose devices those are."))))
