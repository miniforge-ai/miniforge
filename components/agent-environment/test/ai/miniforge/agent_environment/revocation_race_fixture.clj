;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.agent-environment.revocation-race-fixture
  "Pause one test call on a chosen side of the durable admission write."
  (:import [java.util.concurrent TimeoutException]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} wait-ms 10000)

(defn ^{:stratum 0} resume! [gate]
  (deliver (:resume gate) true))

(defn ^{:stratum 0} stopping! [running? stop! provider target]
  (let [stopped (stop! provider target)]
    (reset! running? false)
    stopped))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} await! [reply]
  (let [result (deref reply wait-ms ::timed-out)]
    (if (= ::timed-out result) (throw (TimeoutException.)) result)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} pause! [selected? side {:keys [position entered resume]}]
  (when (and selected? (= position side))
    (deliver entered true)
    (await! resume)))

(defn ^{:stratum 2} stop-then-drain! [running? stop! pending gate provider target]
  (let [stopped (stopping! running? stop! provider target)]
    (resume! gate)
    (await! pending)
    stopped))

(comment (resume! {:resume (promise)}))
