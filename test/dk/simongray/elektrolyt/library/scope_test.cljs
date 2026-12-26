(ns dk.simongray.elektrolyt.library.scope-test
  (:require [clojure.test :refer [deftest is]]
            [dk.simongray.elektrolyt.library.scope :as scope]))

(def alice "/dav/00000000000000aa/")

(def bob "/dav/00000000000000bb/")

(deftest the-scope-of-a-sync-folder
  (is (= "" (scope/scope-of {} nil "x")) "none on a server with one folder for everyone")
  (is (= "" (scope/scope-of {} alice "x"))
      "nor for the first folder, which takes over the library that was there")
  (is (= ".x" (scope/scope-of {alice ""} bob "x")) "a new one for each folder after")
  (is (= ".y" (scope/scope-of {alice "" bob ".y"} bob "x")) "which stays that folder's")
  (is (= "" (scope/scope-of {alice "" bob ".y"} alice "x")))
  (is (= "" (scope/scope-of {alice "" bob ".y"} nil "x"))
      "and the first library again on a server with one folder"))

(deftest names-with-the-scope
  (is (= "" scope/current) "none outside a browser")
  (is (= "dk.simongray.elektrolyt.library" (scope/scoped "dk.simongray.elektrolyt.library"))))

(deftest a-browser-that-stores-nothing
  (is (= :stuck (scope/switched! bob))
      "never takes one listener's library for another's")
  (is (nil? (scope/switched! nil)) "and has the one library where the server has one folder"))
