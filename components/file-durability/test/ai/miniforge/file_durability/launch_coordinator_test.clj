;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.file-durability.launch-coordinator-test
  (:require [ai.miniforge.file-durability.boundary.launch-coordinator :as coordinator]
            [ai.miniforge.file-durability.boundary.launch-ticket :as ticket]
            [ai.miniforge.file-durability.record-call-fixtures :as fixture]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} outcome [result] (get-in result [:anomaly/data :launch/outcome]))

(defn- ^{:stratum 0} wait-for [signal]
  (deref signal (:record/timeout-ms fixture/budget) ::timeout))

(defn- ^{:stratum 0} start! [turn]
  (when (ticket/claim! turn) (:id turn)))

(defn- ^{:stratum 0} observe! [waiting await! turn]
  (when (= :second (:id turn)) (deliver waiting true))
  (await! turn))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} hold! [started release turn]
  (deliver started (:id turn))
  (wait-for release))

(defn- ^{:stratum 1} interrupt-and-wait! [turn]
  (.interrupt (Thread/currentThread))
  (try+ [(outcome (ticket/await! turn)) (Thread/interrupted)]
        (finally (Thread/interrupted))))

(deftest ^{:stratum 1} test-timeout-and-claim-are-mutually-exclusive
  (let [turn (ticket/issue :run (ref false) fixture/budget)
        expired (assoc turn :until (System/nanoTime))]
    (is (= :withdrawn (outcome (ticket/await! expired))))
    (is (not (ticket/claim! turn))))
  (let [turn (ticket/issue :run (ref false) fixture/budget)]
    (is (= :claimed (ticket/claim! turn)))
    (is (= :uncertain (outcome (ticket/await! (assoc turn :until (System/nanoTime))))))
    (is (not (ticket/claim! turn)))))

(deftest ^{:stratum 1} test-reject-unhealthy-sender-and-failed-enqueue
  (let [turn (ticket/issue :run (ref false) fixture/budget)]
    (with-redefs [agent-error (constantly (Exception.))]
      (is (= :busy (outcome (coordinator/submit! turn start!)))))
    (with-redefs [send-off (fn [& _] (throw (IllegalStateException.)))]
      (is (= :withdrawn (outcome (coordinator/submit! turn start!)))))
    (is (not (ticket/claim! turn)))
    (is (= :next (coordinator/submit! (ticket/issue :next (ref false) fixture/budget) start!)))))

(deftest ^{:stratum 1} test-expired-turn-cannot-open-a-descriptor
  (let [turn (ticket/issue :expired (ref false) fixture/budget)
        entered (promise)]
    (is (= :withdrawn (outcome (coordinator/submit! (assoc turn :until (System/nanoTime))
                                                   (partial deliver entered)))))
    (is (= :next (coordinator/submit! (ticket/issue :next (ref false) fixture/budget) start!)))
    (is (not (realized? entered)))))

(defn- ^{:stratum 1} check-waiting! [waiting release]
  (let [turn (ticket/issue :second (ref false) fixture/budget)
        queued (future (coordinator/submit! turn start!))]
    (try+
      (is (= true (wait-for waiting)))
      (is (= :pending @(:phase turn)))
      (is (= :busy (outcome (coordinator/submit! (ticket/issue :third (ref false) fixture/budget) start!))))
      (deliver release :done)
      (is (= :second (wait-for queued)))
      (finally (deliver release :done) (future-cancel queued)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-interruption-prevents-a-late-send-and-preserves-interrupt-status
  (let [turn (ticket/issue :run (ref false) fixture/budget)]
    (is (= [:withdrawn true] (interrupt-and-wait! turn)))
    (is (not (ticket/claim! turn)))))

(deftest ^{:stratum 2} test-a-second-run-can-wait-without-opening-a-second-channel
  (let [started (promise)
        waiting (promise)
        release (promise)
        turn (ticket/issue :first (ref false) fixture/budget)
        first-run (future (coordinator/submit! turn (partial hold! started release)))]
    (try+
      (is (= :first (wait-for started)))
      (with-redefs [ticket/await! (partial observe! waiting ticket/await!)]
        (check-waiting! waiting release))
      (is (= :done (wait-for first-run)))
      (finally (deliver release :done) (future-cancel first-run)))))

(comment (clojure.test/run-tests 'ai.miniforge.file-durability.launch-coordinator-test))
