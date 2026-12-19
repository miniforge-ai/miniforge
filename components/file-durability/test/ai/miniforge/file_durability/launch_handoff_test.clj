;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.file-durability.launch-handoff-test
  (:require [ai.miniforge.file-durability.boundary.record-guard :as guard]
            [ai.miniforge.file-durability.core :as core]
            [ai.miniforge.file-durability.record-call-fixtures :as fixture]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [throw+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} outcome [result] (get-in result [:anomaly/data :launch/outcome]))

(defn- ^{:stratum 0} stop-during-check! [flag launched _reply]
  (dosync (ref-set flag true))
  (partial deliver launched true))

(defn- ^{:stratum 0} snapshot! [_root id _budget prepare! handoff!]
  (handoff! (prepare! id)))

(defn- ^{:stratum 0} lose-reply! [sent]
  (deliver sent true)
  (throw (java.io.IOException.)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-local-stop-before-claim-prevents-the-handoff
  (let [flag (ref false)
        launched (promise)
        prepare! (partial stop-during-check! flag launched)]
    (with-redefs [guard/guard! snapshot!]
      (is (= :withdrawn (outcome (core/with-current-record! :root :run fixture/budget flag prepare!))))
      (is (not (realized? launched))))))

(deftest ^{:stratum 1} test-lost-handoff-reply-is-not-a-refusal
  (let [sent (promise)
        prepare! (constantly (partial lose-reply! sent))]
    (with-redefs [guard/guard! snapshot!]
      (is (= :uncertain (outcome (core/with-current-record! :root :run fixture/budget (ref false) prepare!))))
      (is (realized? sent))
      (is (= :invalid-input (:anomaly/type (core/with-current-record! :root :run fixture/budget
                                                                     (ref false) (constantly nil))))))))

(deftest ^{:stratum 1} test-thrown-data-does-not-disable-the-next-handoff
  (with-redefs [guard/guard! snapshot!]
    (let [launch! #(core/with-current-record! :root %1 fixture/budget (ref false) (constantly %2))]
      (is (= :uncertain (outcome (launch! :first #(throw+ {:problem :unavailable})))))
      (is (= :sent (launch! :second (constantly :sent)))))))

(comment (clojure.test/run-tests 'ai.miniforge.file-durability.launch-handoff-test))
