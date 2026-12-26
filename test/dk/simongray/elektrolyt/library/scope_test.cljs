(ns dk.simongray.elektrolyt.library.scope-test
  (:require [clojure.test :refer [deftest is]]
            [dk.simongray.elektrolyt.library.scope :as scope]))

(deftest the-scope-of-a-listener
  (is (= "" (scope/scope-of {} nil "x")) "none where the server names nobody")
  (is (= "" (scope/scope-of {} "alice" "x"))
      "nor for the first listener, who keeps the library that was there")
  (is (= ".x" (scope/scope-of {"alice" ""} "bob" "x")) "a new one for each listener after")
  (is (= ".y" (scope/scope-of {"alice" "" "bob" ".y"} "bob" "x")) "which stays theirs")
  (is (= "" (scope/scope-of {"alice" "" "bob" ".y"} "alice" "x")))
  (is (= "" (scope/scope-of {"alice" "" "bob" ".y"} nil "x"))
      "and the first library again where the server stops naming them"))

(deftest names-with-the-scope
  (is (= "" scope/current) "none outside a browser")
  (is (= "dk.simongray.elektrolyt.library" (scope/scoped "dk.simongray.elektrolyt.library"))))
