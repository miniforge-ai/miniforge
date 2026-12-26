;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.registry-limits-test
  "Which limits a registry's client starts with, and which it refuses."
  (:require
   [ai.miniforge.hosting-target.registry-limits :as sut]
   [clojure.test :refer [deftest is testing]]
   [malli.error :as me])
  (:import
   [clojure.lang ExceptionInfo]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} refused-keys
  "The keys that the error for `limits` names, or nil when they are taken."
  [limits]
  (try
    (sut/checked limits)
    nil
    (catch ExceptionInfo e (keys (me/humanize (get-in (ex-data e) [:data :explain]))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-bad-limit-is-refused-by-name-test
  (testing "given the shipped limits → they are taken"
    (is (nil? (refused-keys sut/limits))))
  (doseq [k (keys sut/limits)
          [given limits] (into [["no value" (dissoc sut/limits k)]]
                               (for [bad [0 -1 1.5 "60000" nil]] [(pr-str bad) (assoc sut/limits k bad)]))]
    (testing (str "given " given " for " k " → the limits are refused, and the error names the key")
      (is (= [k] (refused-keys limits))))))
