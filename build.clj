(ns build
  "Build the app's server as one jar, compiled ahead of time so that it
  starts fast:

      clojure -T:build server   ; target/elektrolyt.jar

  Run the jar from a folder with a release of the app in target/release,
  and name the server's namespace, since the jar's main class is
  clojure.main:

      java -jar target/elektrolyt.jar -m dk.simongray.elektrolyt.server"
  (:require [clojure.tools.build.api :as b]))

(def class-dir
  "Where the server's compiled classes are staged."
  "target/server-classes")

(def server-jar
  "The jar of the server, with everything that it needs."
  "target/elektrolyt.jar")

(defn server
  "Build the server as one jar, compiled ahead of time so that it starts
  fast."
  [_]
  (let [basis (b/create-basis {:project "deps.edn" :aliases [:server]})]
    (b/delete {:path class-dir})
    (b/compile-clj {:basis      basis
                    :ns-compile '[dk.simongray.elektrolyt.server]
                    :class-dir  class-dir})
    (b/uber {:class-dir class-dir
             :uber-file server-jar
             :basis     basis
             :main      'clojure.main})))
