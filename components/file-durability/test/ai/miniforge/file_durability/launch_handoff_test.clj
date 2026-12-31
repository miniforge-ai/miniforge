;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.file-durability.launch-handoff-test
  (:require [ai.miniforge.file-durability.boundary.launch-ticket :as ticket]
            [ai.miniforge.file-durability.boundary.probe-deadline :as deadline]
            [ai.miniforge.file-durability.boundary.record-guard :as guard]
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

(deftest ^{:stratum 0} test-composite-ticket-keeps-worker-limits
  (let [budget (assoc fixture/budget :launch/record-count 4)]
    (with-redefs [guard/guard! (fn [_ _ worker _ _] worker)]
      (is (= fixture/budget (core/with-current-record! :root :run budget (ref false) identity))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-one-fixed-deadline-covers-all-serial-reads
  (let [startup-ms 10
        operation-ms 5
        exit-ms 1
        reads 4
        worker (assoc fixture/budget :record/timeout-ms operation-ms :record/exit-timeout-ms exit-ms)
        cold (assoc worker :record/startup-timeout-ms startup-ms)
        composite (assoc cold :launch/record-count reads)
        issued #(ticket/issue :run (ref false) %)
        now (atom 0)]
    (with-redefs [deadline/after-ms identity
                  deadline/live? #(< @now %)
                  deadline/remaining-ms #(max 0 (- % @now))]
      (let [single (issued cold)
            turn (issued composite)
            pending (issued composite)]
        (is (= (+ startup-ms operation-ms exit-ms) (:until single)))
        (is (= (* reads (:until single)) (:until turn)))
        (is (= (* reads (+ operation-ms exit-ms)) (:until (issued (dissoc composite :record/startup-timeout-ms)))))
        (reset! now (dec (:until single)))
        (is (= :claimed (ticket/claim! turn)))
        (reset! now (inc (:until single)))
        (is (= :withdrawn (outcome (ticket/await! single))))
        (is (deadline/live? (:until turn)))
        (reset! now (:until turn))
        (is (nil? (ticket/claim! pending)))
        (is (= :withdrawn (outcome (ticket/await! pending))))
        (is (= :uncertain (outcome (ticket/await! turn))))
        (is (nil? (ticket/claim! turn)))))))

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
