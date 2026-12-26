(ns dk.simongray.elektrolyt.library.scope
  "Which of this browser's libraries is in use.

  A server that tells its listeners apart names the one who asks, in the
  :listener of /api/server. Each listener then has a library of their own
  in this browser. The names of its databases and of its device id end in
  a suffix, the scope. The first listener that the browser meets keeps the
  names without a suffix, so that the library that was already there stays
  theirs.

  The scope is read once, when the page loads. When the server names
  another listener, the page stores the name and loads again."
  (:require [dk.simongray.elektrolyt.runtime.local :as local]))

(def listener-key
  "The localStorage key of the name of the listener whose library is in
  use."
  "dk.simongray.elektrolyt.listener")

(def scopes-key
  "The localStorage key of the scope of each listener that this browser
  has met, a map as EDN."
  "dk.simongray.elektrolyt.scopes")

(defn scope-of
  "The scope of `listener`, a name or nil for nobody, given the `scopes`
  that the browser has assigned so far, a map of name to scope. A listener
  without one gets the empty scope if they're the first, and otherwise a
  scope made from the `fresh` id."
  [scopes listener fresh]
  (cond
    (nil? listener)             ""
    (contains? scopes listener) (get scopes listener)
    (empty? scopes)             ""
    :else                       (str "." fresh)))

(defn stored-scope
  "The scope of the listener that this browser has stored as the one in
  use."
  []
  (get (local/stored-edn scopes-key) (local/stored listener-key) ""))

;; A web worker has no localStorage, so the page passes its scope to the
;; worker as the worker's name
(def current
  "The scope of the library in use: a suffix, or the empty string."
  (if (exists? js/document)
    (stored-scope)
    (or (some-> js/globalThis .-name) "")))

(defn scoped
  "The `name` of a database or of a key, with the scope of the library in
  use at its end."
  [name]
  (str name current))

(defn switched!
  "Store `listener`, the name that the server gave whoever uses this
  browser, or nil for nobody, as the one in use. Returns :reload if their
  library isn't the one that the page has loaded, :stuck if it isn't and
  the browser couldn't store the change either, and nil if it is."
  [listener]
  (let [scopes (or (local/stored-edn scopes-key) {})
        scope  (scope-of scopes listener (subs (str (random-uuid)) 0 8))]
    (if listener
      (do (local/store-edn! scopes-key (assoc scopes listener scope))
          (local/store! listener-key listener))
      (local/forget! listener-key))
    (cond
      (= scope current)        nil
      (= scope (stored-scope)) :reload
      :else                    :stuck)))
