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

(defn- ^{:stratum 0} start! [turn]
  (when (ticket/claim! turn) (:id turn)))

(defn- ^{:stratum 0} observe! [waiting await! turn]
  (when (= :second (:id turn)) (deliver waiting true))
  (await! turn))

(defn- ^{:stratum 0} hold! [started release turn]
  (deliver started (:id turn))
  (fixture/await-signal release))

(defn- ^{:stratum 0} transition! [turn action]
  (case action
    :claim (ticket/claim! turn)
    :stop (ref-set (:stopped? turn) true)
    :withdraw (ticket/withdraw! turn)))

;------------------------------------------------------------------------------ Layer 1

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
      (is (= true (fixture/await-signal waiting)))
      (is (= :pending @(:phase turn)))
      (is (= :busy (outcome (coordinator/submit! (ticket/issue :third (ref false) fixture/budget) start!))))
      (deliver release :done)
      (is (= :second (fixture/await-signal queued)))
      (finally (deliver release :done) (future-cancel queued)))))

(defn- ^{:stratum 1} race! [winner loser]
  ;; Give the loser a real, readable pre-commit snapshot. Without ensure,
  ;; a stale claim could still commit a write to the separate phase ref.
  (let [turn (ticket/issue :run (ref false :min-history 1) fixture/budget)
        snapshot (promise)
        resume (promise)
        sends (atom 0)
        handoff! (fn [result] (when (= :claimed result) (swap! sends inc)) result)
        delayed (future
                  (handoff!
                   (dosync
                     (deliver snapshot [@(:phase turn) @(:stopped? turn)])
                     (if (true? (fixture/await-signal resume))
                       (transition! turn loser)
                       ::timed-out))))]
    (try+
      (is (= [:pending false] (fixture/await-signal snapshot)))
      (let [first-result (handoff! (dosync (transition! turn winner)))]
        (deliver resume true)
        (let [last-result (fixture/await-signal delayed)]
          (is (nil? (ticket/claim! turn)))
          [(or (outcome first-result) first-result) (or (outcome last-result) last-result) @sends]))
      (finally (deliver resume true) (future-cancel delayed)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-overlapping-stop-or-withdrawal-and-claim
  (is (= [true nil 0] (race! :stop :claim)))
  (is (= [:withdrawn nil 0] (race! :withdraw :claim)))
  (is (= [:claimed true 1] (race! :claim :stop)))
  (is (= [:claimed :uncertain 1] (race! :claim :withdraw))))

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
      (is (= :first (fixture/await-signal started)))
      (with-redefs [ticket/await! (partial observe! waiting ticket/await!)]
        (check-waiting! waiting release))
      (is (= :done (fixture/await-signal first-run)))
      (finally (deliver release :done) (future-cancel first-run)))))

(comment (clojure.test/run-tests 'ai.miniforge.file-durability.launch-coordinator-test))
