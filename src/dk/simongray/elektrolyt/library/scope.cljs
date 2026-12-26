(ns dk.simongray.elektrolyt.library.scope
  "Which of this browser's libraries is in use.

  A server that keeps a sync folder for each listener gives every folder
  an address of its own, the :sync-path of /api/server. The browser keeps
  a library for each such folder. The names of the library's databases,
  channels and device id end in a suffix, the scope. The first folder has
  the names without a suffix, so a library that was there before the
  server told its listeners apart becomes that listener's.

  The scope is read once, when the page loads. When the server answers
  with another folder, the page stores that and loads again."
  (:require [dk.simongray.elektrolyt.runtime.local :as local]))

(def folder-key
  "The localStorage key of the address of the sync folder whose library is
  in use."
  "dk.simongray.elektrolyt.folder")

(def scopes-key
  "The localStorage key of the scope of each sync folder that this browser
  has a library for, a map as EDN."
  "dk.simongray.elektrolyt.scopes")

(defn scope-of
  "The scope of the sync folder at `path`, given the `scopes` assigned so
  far, a map of path to scope, and an id `fresh` to make a new scope from.
  A folder without a scope gets the empty one if none is assigned yet, and
  a new one otherwise. A nil `path`, from a server with one folder for
  everyone, has the empty scope."
  [scopes path fresh]
  (cond
    (nil? path)             ""
    (contains? scopes path) (get scopes path)
    (empty? scopes)         ""
    :else                   (str "." fresh)))

(defn stored-scope
  "The scope of the sync folder that this browser has stored as the one in
  use."
  []
  (get (local/stored-edn scopes-key) (local/stored folder-key) ""))

;; A web worker has no localStorage, so the page passes its scope to the
;; worker as the worker's name
(def current
  "The scope of the library in use: a suffix, or the empty string."
  (if (exists? js/document)
    (stored-scope)
    (or (some-> js/globalThis .-name) "")))

(defn scoped
  "The `name` of a database, a channel or a key, with the scope of the
  library in use at its end."
  [name]
  (str name current))

;; A browser that can't read or write localStorage would put every
;; listener in one library, which must never sync into another's folder
(defn switched!
  "Store the sync folder at `path` as the one whose library is in use, or
  no folder with nil. Returns :reload if the page has another library
  loaded, :stuck if it has and the browser didn't store the change, and
  nil if the page has the right one."
  [path]
  (let [scopes (or (local/stored-edn scopes-key) {})
        scope  (scope-of scopes path (subs (str (random-uuid)) 0 8))]
    (if path
      (do (local/store-edn! scopes-key (assoc scopes path scope))
          (local/store! folder-key path))
      (local/forget! folder-key))
    (cond
      (not= path (local/stored folder-key)) :stuck
      (not= scope (stored-scope))           :stuck
      (= scope current)                     nil
      :else                                 :reload)))
