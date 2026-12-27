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
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [dk.simongray.like-minded.store.encrypted :as encrypted]
            [dk.simongray.like-minded.store.folder :as folder]
            [dk.simongray.mind-meld :as crdt]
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
;;
;; A device that was removed can't sync again under its id, and the
;; listener can remove the server's devices while it's no device of
;; theirs, e.g. while their documents are sealed. So an id also has a
;; generation, which goes up when the device finds that it was removed.
(defn ids
  "The ids of the server's two devices for the sync folder named `folder`,
  as a map of the :library's and the :gpodder API's, each in the
  generation that `generations` has for it, 0 by default.

  A listener's folder gets ids with the start of a hash of its name, and
  the registry's own folder, the empty string, gets them without. An id
  of a later generation ends in the generation's number."
  ([folder]
   (ids folder nil))
  ([folder generations]
   (let [hash (when (seq folder)
                (-> (MessageDigest/getInstance "SHA-256")
                    (.digest (.getBytes ^String folder "UTF-8"))
                    (->> (.formatHex (HexFormat/of)))
                    (subs 0 8)
                    (->> (str "-"))))
         id   (fn [base kind]
                (let [n (get generations kind 0)]
                  (str base hash (when (pos? n) (str "-" n)))))]
     {:library (id "elektrolyt-server" :library)
      :gpodder (id "elektrolyt-server-gpodder" :gpodder)})))

(defn next-generations
  "The generations of the server's two ids for the sync folder named
  `folder` that follow `generations`, given the listener's `profile`: for
  each id, the first generation from its own that the profile doesn't
  have as removed."
  [folder generations profile]
  (into {}
        (for [kind [:library :gpodder]]
          [kind (->> (iterate inc (get generations kind 0))
                     (remove #(crdt/retired? profile (kind (ids folder {kind %}))))
                     first)])))

(defn own?
  "Whether the sync document `name` is that of one of the server's own
  devices, of any generation."
  [name]
  (str/starts-with? name "elektrolyt-server"))

(def generations-name
  "The name of the document in a device's data folder that holds the
  generations of its two ids."
  "generations.edn")

(defn- stores
  "The stores of the sync folder named `folder` in `registry` and of its
  device's data folder, as a map of the :sync-store and the :data-store."
  [{:keys [sync-dir data-dir] :as registry} folder]
  {:sync-store (folder/store (str (io/file sync-dir folder)))
   :data-store (folder/store (str (io/file data-dir folder)))})

(defn sealed?
  "Whether `sync-store` holds a sealed document of a device other than the
  server's own."
  [sync-store]
  (boolean (some (fn [{:keys [name]}]
                   (and (str/ends-with? name ".edn")
                        (not (own? name))
                        (encrypted/envelope (:body ((:fetch sync-store) name {})))))
                 ((:list sync-store)))))

;; The folder is marked first. A gpodder call that's under way may write
;; after the documents are deleted, and it sees the mark when it ends.
(defn- forget!
  "Mark the sync folder named `folder` in `registry` as sealed, and remove
  what the server's devices left of it: their sync documents, their saved
  feeds and the book of the gpodder API."
  [{:keys [devices] :as registry} folder]
  (let [{:keys [sync-store data-store]} (stores registry folder)
        [before _]                      (swap-vals! devices assoc folder :sealed)]
    (when (not= :sealed (get before folder))
      (tel/log! {:level :info :id :device/sealed :data {:folder folder}}
                "The server is no device of a folder whose documents are sealed"))
    (doseq [{:keys [name]} ((:list sync-store))
            :when (and (own? name) (str/ends-with? name ".edn"))]
      ((:delete sync-store) name))
    (doseq [{:keys [name]} ((:list data-store))]
      ((:delete data-store) name))
    nil))

;; The server has no login, so the gpodder API lets in whoever reaches it,
;; which is also who can read and write the sync folder
(defn device!
  "The device of the sync folder named `folder` in `registry`, where the
  empty string names the registry's own folder. It's nil for a folder with
  sealed documents, after removing what the server's devices left of it.

  The device is made at the first call, with its library restored from
  its data folder. It's a map of the :lib atom, the :sync-store, the
  :data-store, the :gpodder handler, and the :generations and :ids of
  its two devices."
  [{:keys [devices] :as registry} folder]
  (let [made? #(map? (get @devices folder))]
    (if (made?)
      (get @devices folder)
      (locking devices
        (let [{:keys [sync-store data-store]} (stores registry folder)
              ;; a document that doesn't read starts the ids over, and
              ;; the first step finds the generations again
              generations (merge {:library 0 :gpodder 0}
                                 (try
                                   (let [m (some-> ((:fetch data-store) generations-name {})
                                                   :body
                                                   edn/read-string)]
                                     (when (map? m)
                                       m))
                                   (catch Exception _ nil)))
              {:keys [library gpodder] :as own} (ids folder generations)
              logged (fn [id text {:keys [error] :as result}]
                       (when error
                         (tel/log! {:level :warn :id id :data {:folder folder :problem error}}
                                   text))
                       result)]
          (cond
            (made?)
            (get @devices folder)

            (sealed? sync-store)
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
                  made     {:lib         lib
                            :sync-store  sync-store
                            :data-store  data-store
                            :gpodder     handler
                            :generations generations
                            :ids         own}]
              (doseq [problem (:report restored)]
                (tel/log! {:level :warn :id :device/restore-failed
                           :data  {:folder folder :problem problem}}
                          "A saved document of the server's library didn't read"))
              (swap! devices assoc folder made)
              made)))))))

;; A step holds the text and the parsed form of every feed that it
;; fetched until all of them are in. Under the image's heap of 320 MB, a
;; step over 64 MB of feed text passed (eight feeds of 8 MB, and four of
;; 16 MB), and one over 128 MB ran out of memory. That was measured on
;; 2026-12-27 with made-up feeds of 2 kB an episode. So a step takes at
;; most 40 MB: two feeds of 20 MB, which doc/smooth-frontend.md takes for
;; a large feed. The feeds that are due beyond that wait for the next
;; steps, the earliest first.
(def limits
  "The limits of the fetches of a step, which the options of step! go
  over: how many feeds it fetches, how many at once, and how large each
  may be."
  {:max-feeds   2
   :concurrency 2
   :max-bytes   (* 20 1024 1024)})

(defn step!
  "Run a step of the device of the sync folder named `folder` in
  `registry`, with the `opts` of app.device's step! over the limits. The
  step syncs, fetches the feeds that are due, saves the library if its
  feeds changed, and unloads the feeds from memory. It logs what went
  wrong.

  A device that the listener removed gets an id of the next generation,
  and is made again with it at its next use. Returns the library, or nil
  for a folder with sealed documents, also when the step itself found the
  first of them."
  ([registry folder]
   (step! registry folder {}))
  ([{:keys [devices] :as registry} folder opts]
   (when-let [{:keys [lib sync-store data-store generations]} (device! registry folder)]
     (let [before  (select-keys @lib device/saved-keys)
           stepped (device/step! @lib (library/backend sync-store)
                                 (merge limits opts {:store data-store}))]
       (if (and (some (comp #{:sync/unreadable-document} :id) (:report stepped))
                (sealed? sync-store))
         (forget! registry folder)
         ;; a merge keeps the atom's own skeletons, so they're taken again
         ;; from the feeds that the step fetched
         (let [library (swap! lib #(device/remembered (library/merge % (:library stepped))))
               later   (next-generations folder generations (:profile library))]
           (doseq [{:keys [id] :as problem} (:report stepped)
                   :when (or (= :sync/backend-failed id)
                             (not= "sync" (some-> id namespace)))]
             (tel/log! {:level :warn :id :device/step-problem
                        :data  {:folder folder :problem problem}}
                       "The server's device couldn't sync or fetch a feed"))
           (when (not= generations later)
             ((:put data-store) generations-name (pr-str later) {})
             (swap! devices dissoc folder)
             (tel/log! {:level :warn :id :device/removed
                        :data  {:folder folder :ids (ids folder later)}}
                       "A device of the server was removed, so it joins again under a new id"))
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
  inside the registry's own but the hidden ones, which no listener's
  folder is. Without, it's the registry's own folder, which the empty
  string names."
  [{:keys [sync-dir] :as registry} listeners?]
  (if listeners?
    (for [^File file (.listFiles (io/file sync-dir))
          :when (and (.isDirectory file)
                     (not (str/starts-with? (.getName file) ".")))]
      (.getName file))
    [""]))

(defn start!
  "Run a step of each device in `registry` now, and again step-seconds
  after each round has ended. With `listeners?`, the devices are those of
  the listeners' folders. Returns the executor that runs the steps."
  [registry listeners?]
  (let [stopped? #(.isInterrupted (Thread/currentThread))
        ;; the executor runs no more rounds after one that throws, which
        ;; logging a failed step can do too, e.g. when memory is short
        round    (fn []
                   (try
                     (doseq [folder (folders registry listeners?)
                             :while (not (stopped?))]
                       (try
                         (step! registry folder)
                         (catch InterruptedException _
                           (.interrupt (Thread/currentThread)))
                         (catch Throwable e
                           (when-not (stopped?)
                             (tel/log! {:level :error :id :device/step-failed :error e
                                        :data  {:folder folder}}
                                       "A step of the server's device failed")))))
                     (catch Throwable _)))]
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
  [{:keys [devices] :as registry} folder-fn]
  (fn [request]
    (let [folder (folder-fn request)
          device (some->> folder (device! registry))
          refuse #(do (forget! registry folder)
                      (ring/text-response 403 "The listener's documents are sealed, so the server can't sync them."))]
      (cond
        (nil? folder)
        (ring/text-response 403 "The server doesn't know whose devices those are.")

        ;; the listener may have sealed their documents since the
        ;; device's last step, which the call would write beside
        (or (nil? device) (sealed? (:sync-store device)))
        (refuse)

        :else
        (let [response ((:gpodder device) request)]
          ;; a step may have found them sealed while the call ran, which
          ;; may then have written after the step removed everything
          (if (= :sealed (get @devices folder))
            (refuse)
            response))))))
