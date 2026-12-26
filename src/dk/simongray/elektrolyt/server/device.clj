(ns dk.simongray.elektrolyt.server.device
  "The server as one of the listener's devices, with podcast-clj's
  app.device: a library that syncs through the sync folder and keeps the
  listener's feeds current, and the gpodder API over the same folder, so
  that AntennaPod and similar apps share the subscriptions and the play
  progress.

  The gpodder API names an episode by the URL of its media file, which
  only a device that has fetched the feeds can do, so the two come
  together. Each sync folder has a device of its own, so each listener
  has one where the server keeps a folder for each. A device saves the
  slim part of its feeds to a data folder. Between its steps it holds
  only a skeleton of each feed in memory.
  https://gpoddernet.readthedocs.io/en/latest/api/index.html

  A listener who seals their documents hides them from whoever keeps the
  folder, which includes this server. So a folder with sealed documents
  has no device, and what the server's devices wrote and saved for it is
  removed."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [dk.simongray.like-minded.store.encrypted :as encrypted]
            [dk.simongray.like-minded.store.folder :as folder]
            [dk.simongray.podcast.app.device :as device]
            [dk.simongray.podcast.app.library :as library]
            [dk.simongray.podcast.util.ring :as ring]
            [taoensso.telemere :as tel])
  (:import [java.io File]
           [java.security MessageDigest]
           [java.util HexFormat]
           [java.util.concurrent Executors ScheduledExecutorService TimeUnit]))

(def step-seconds
  "How long the devices rest between two rounds of steps."
  60)

(defn registry
  "The devices of the sync folders in `sync-dir`, which save their feeds
  below `data-dir`: a map of both folders and an atom of the devices made
  so far, by the name of each one's folder."
  [sync-dir data-dir]
  {:sync-dir sync-dir
   :data-dir data-dir
   :devices  (atom {})})

;; In one process, like-minded lets a device run one step at a time, and
;; it tells the devices apart by their ids. With one id for every folder,
;; the gpodder calls of two listeners would hold each other's syncs up.
(defn ids
  "The ids of the server's two devices for the sync folder named `folder`,
  as a map of the :library's and the :gpodder API's. A listener's folder
  gets ids that end in the start of a hash of its name. The registry's
  own folder, the empty string, gets them plain."
  [folder]
  (let [suffix (when (seq folder)
                 (-> (MessageDigest/getInstance "SHA-256")
                     (.digest (.getBytes ^String folder "UTF-8"))
                     (->> (.formatHex (HexFormat/of)))
                     (subs 0 8)
                     (->> (str "-"))))]
    {:library (str "elektrolyt-server" suffix)
     :gpodder (str "elektrolyt-server-gpodder" suffix)}))

(defn- stores
  "The stores of the sync folder named `folder` in `registry` and of its
  device's data folder, as a map of the :sync-store and the :data-store."
  [{:keys [sync-dir data-dir] :as registry} folder]
  {:sync-store (folder/store (str (io/file sync-dir folder)))
   :data-store (folder/store (str (io/file data-dir folder)))})

(defn sealed?
  "Whether `sync-store` holds a sealed document of a device other than the
  server's own, whose ids are `own`."
  [sync-store own]
  (let [own (set (map #(str % ".edn") (vals own)))]
    (boolean (some (fn [{:keys [name]}]
                     (and (str/ends-with? name ".edn")
                          (not (own name))
                          (encrypted/envelope (:body ((:fetch sync-store) name {})))))
                   ((:list sync-store))))))

(defn- forget!
  "Remove what the server's devices left of the sync folder named `folder`
  in `registry`: their two sync documents, their saved feeds and the book
  of the gpodder API. The folder is marked as sealed."
  [{:keys [devices] :as registry} folder]
  (let [{:keys [sync-store data-store]} (stores registry folder)]
    (doseq [id (vals (ids folder))]
      ((:delete sync-store) (str id ".edn")))
    (doseq [{:keys [name]} ((:list data-store))]
      ((:delete data-store) name))
    (swap! devices assoc folder :sealed)
    nil))

;; The server has no login, so the gpodder API lets in whoever reaches it,
;; which is also who can read and write the sync folder
(defn device!
  "The device of the sync folder named `folder` in `registry`, where the
  empty string names the registry's own folder. It's nil for a folder with
  sealed documents, after removing what the server's devices left of it.

  The device is made at the first call, with its library restored from
  its data folder. It's a map of the :lib atom, the :sync-store, the
  :data-store and the :gpodder handler."
  [{:keys [devices] :as registry} folder]
  (let [made? #(map? (get @devices folder))]
    (if (made?)
      (get @devices folder)
      (locking devices
        (let [{:keys [sync-store data-store]} (stores registry folder)
              {:keys [library gpodder]}       (ids folder)
              logged (fn [id text {:keys [error] :as result}]
                       (when error
                         (tel/log! {:level :warn :id id :data {:folder folder :problem error}}
                                   text))
                       result)]
          (cond
            (made?)
            (get @devices folder)

            (sealed? sync-store (ids folder))
            (forget! registry folder)

            :else
            (let [restored (device/restore! (device/make {:id   library
                                                          :name "Elektrolyt's server"})
                                            data-store)
                  lib      (atom (:library restored))
                  book     (logged :device/book-unreadable
                                   "The book of the gpodder API didn't read"
                                   (device/read-book! data-store))
                  handler  (device/gpodder-handler
                            sync-store
                            #(deref lib)
                            (constantly true)
                            {:id         gpodder
                             :name       "Elektrolyt's server, for gpodder apps"
                             :book       (:book book)
                             :on-book-fn #(logged :device/book-not-saved
                                                  "The book of the gpodder API couldn't be saved"
                                                  (device/save-book! data-store %))})
                  made     {:lib        lib
                            :sync-store sync-store
                            :data-store data-store
                            :gpodder    handler}]
              (doseq [problem (:report restored)]
                (tel/log! {:level :warn :id :device/restore-failed
                           :data  {:folder folder :problem problem}}
                          "A saved document of the server's library didn't read"))
              (swap! devices assoc folder made)
              made)))))))

(defn step!
  "Run a step of the device of the sync folder named `folder` in
  `registry`, with the `opts` of app.device's step!. The step syncs,
  fetches the feeds that are due, saves the library if its feeds changed,
  and unloads the feeds from memory. It logs what went wrong.

  Returns the library, or nil for a folder with sealed documents, also
  when the step itself found the first of them."
  ([registry folder]
   (step! registry folder {}))
  ([registry folder opts]
   (when-let [{:keys [lib sync-store data-store]} (device! registry folder)]
     (let [before  (select-keys @lib device/saved-keys)
           stepped (device/step! @lib (library/backend sync-store)
                                 (assoc opts :store data-store))]
       (if (and (some (comp #{:sync/unreadable-document} :id) (:report stepped))
                (sealed? sync-store (ids folder)))
         (forget! registry folder)
         ;; a merge keeps the atom's own skeletons, so they're taken again
         ;; from the feeds that the step fetched
         (let [library (swap! lib #(device/remembered (library/merge % (:library stepped))))]
           ;; a device that the listener removed syncs no more, which
           ;; nothing else would say
           (doseq [{:keys [id] :as problem} (:report stepped)
                   :when (or (#{:sync/backend-failed :sync/retired-device} id)
                             (not= "sync" (some-> id namespace)))]
             (tel/log! {:level :warn :id :device/step-problem
                        :data  {:folder folder :problem problem}}
                       "The server's device couldn't sync or fetch a feed"))
           (when (not= before (select-keys library device/saved-keys))
             (when-let [error (:error (device/save! library data-store))]
               (tel/log! {:level :warn :id :device/save-failed
                          :data  {:folder folder :problem error}}
                         "The server's library couldn't be saved")))
           (let [{:keys [library report]} (library/unload! @lib data-store :all)]
             (doseq [problem report]
               (tel/log! {:level :warn :id :device/unload-failed
                          :data  {:folder folder :problem problem}}
                         "The server's feeds couldn't be unloaded"))
             (swap! lib library/merge library))))))))

(defn folders
  "The names of the sync folders in `registry` that get a device. With
  `listeners?`, they're the folders of the listeners, i.e. every folder
  inside the registry's own. Without, it's the registry's own folder,
  which the empty string names."
  [{:keys [sync-dir] :as registry} listeners?]
  (if listeners?
    (for [^File file (.listFiles (io/file sync-dir))
          :when (.isDirectory file)]
      (.getName file))
    [""]))

(defn start!
  "Run a step of each device in `registry` now, and again step-seconds
  after each round has ended. With `listeners?`, the devices are those of
  the listeners' folders. Returns the executor that runs the steps."
  [registry listeners?]
  (let [stopped? #(.isInterrupted (Thread/currentThread))
        round    (fn []
                   (doseq [folder (folders registry listeners?)
                           :while (not (stopped?))]
                     (try
                       (step! registry folder)
                       (catch InterruptedException _
                         (.interrupt (Thread/currentThread)))
                       ;; the executor runs no more rounds after one that
                       ;; throws
                       (catch Throwable e
                         (when-not (stopped?)
                           (tel/log! {:level :error :id :device/step-failed :error e
                                      :data  {:folder folder}}
                                     "A step of the server's device failed"))))))]
    (doto (Executors/newSingleThreadScheduledExecutor)
      (.scheduleWithFixedDelay ^Runnable round 0 step-seconds TimeUnit/SECONDS))))

(defn stop!
  "Stop the rounds of steps that `executor` runs."
  [^ScheduledExecutorService executor]
  (.shutdownNow executor)
  nil)

(defn gpodder-handler
  "A Ring handler of the gpodder API over the devices in `registry`, where
  the function `folder-fn` returns the name of the sync folder that a
  request is for, or nil for a request that names nobody. It refuses such
  a request, and one for a folder with sealed documents."
  [registry folder-fn]
  (fn [request]
    (let [folder (folder-fn request)
          device (some->> folder (device! registry))
          ;; the listener may have sealed their documents since the
          ;; device's last step, which the handler would write beside
          device (when device
                   (if (sealed? (:sync-store device) (ids folder))
                     (forget! registry folder)
                     device))]
      (cond
        device ((:gpodder device) request)
        folder (ring/text-response 403 "The listener's documents are sealed, so the server can't sync them.")
        :else  (ring/text-response 403 "The server doesn't know whose devices those are.")))))
