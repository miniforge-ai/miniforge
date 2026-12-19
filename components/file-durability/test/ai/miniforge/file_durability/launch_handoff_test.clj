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

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-local-stop-before-claim-prevents-the-handoff
  (let [flag (ref false)
        launched (promise)
        prepare! (partial stop-during-check! flag launched)]
    (with-redefs [guard/guard! snapshot!]
      (is (= :withdrawn (outcome (core/with-current-record! :root :run fixture/budget flag prepare!))))
      (is (not (realized? launched))))))

(deftest ^{:stratum 1} test-lost-reply-neither-refuses-nor-disables-the-next-handoff
  (with-redefs [guard/guard! snapshot!]
    (let [launch! #(core/with-current-record! :root %1 fixture/budget (ref false) (constantly %2))]
      (is (= :invalid-input (:anomaly/type (launch! :invalid nil))))
      (doseq [failure [(java.io.IOException.) {:problem :unavailable}]]
        (let [sent (promise)
              lose! #(do (deliver sent true) (throw+ failure))]
          (is (= :uncertain (outcome (launch! :first lose!))))
          (is (realized? sent))
          (is (= :sent (launch! :second (constantly :sent)))))))))

(comment (clojure.test/run-tests 'ai.miniforge.file-durability.launch-handoff-test))
