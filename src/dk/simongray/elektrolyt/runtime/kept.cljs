(ns dk.simongray.elektrolyt.runtime.kept
  "Values saved by key in this browser's IndexedDB without any encoding,
  e.g. the handle of a folder that the listener picked, which localStorage
  can't hold.

  The values have a database of their own, so that neither saving the
  library nor clearing the caches touches them."
  (:require [taoensso.telemere :as tel]))

(def database
  "The name of the IndexedDB database of the saved values."
  "dk.simongray.elektrolyt.kept")

;; Indexed Database API 3.0: a request's result is available at its
;; success event. Values are stored with the structured clone algorithm,
;; which can clone a FileSystemHandle too. An open connection would block
;; a later version of the database from opening in another tab, so each
;; connection is closed after use.
;; https://www.w3.org/TR/IndexedDB/
;; https://fs.spec.whatwg.org/#api-filesystemhandle
(defn- asked!
  "Call `f` with the object store of the values, in a transaction of
  `mode`, and return a promise of the result of the request that `f`
  makes. The promise rejects if the browser refuses."
  [mode f]
  (let [settled (fn [^js request resolve reject]
                  (set! (.-onsuccess request) #(resolve (.-result request)))
                  (set! (.-onerror request) #(reject (.-error request))))
        opened  (js/Promise.
                 (fn [resolve reject]
                   (let [^js request (.open js/indexedDB database 1)]
                     (set! (.-onupgradeneeded request)
                           #(.createObjectStore (.-result request) "values"))
                     (settled request resolve reject))))]
    (.then opened
           (fn [^js db]
             (.finally (js/Promise.
                        (fn [resolve reject]
                          (settled (f (.objectStore (.transaction db "values" mode)
                                                    "values"))
                                   resolve
                                   reject)))
                       #(.close db))))))

;; A value that can't be read isn't the same as none: what the browser
;; saved may say how it syncs, and a caller that took a failed read for
;; nothing would sync another way
(defn kept!
  "Returns a promise of the value saved under `key`, or of nil if there's
  none. The promise rejects if the browser can't read it."
  [key]
  (asked! "readonly" #(.get ^js % key)))

(defn keep!
  "Save `value` under `key`, and return a promise. The value has to be one
  that the browser can clone, e.g. a JavaScript object of strings and
  handles. If the browser refuses, e.g. in a private window, nothing is
  saved, and the promise resolves all the same."
  [key value]
  (.catch (asked! "readwrite" #(.put ^js % value key))
          (fn [e]
            (tel/log! {:level :warn :id :kept/not-saved :error e}
                      "The browser didn't save a value"))))
