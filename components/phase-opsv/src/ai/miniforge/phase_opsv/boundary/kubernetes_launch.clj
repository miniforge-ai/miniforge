;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-launch
  "Transfer the one pending transport from a guarded sender to its caller without waiting for a response."
  (:require [ai.miniforge.phase-opsv.boundary.http-transport :as transport]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-http :as http]
            [ai.miniforge.phase-opsv.boundary.kubernetes-launch-failure :as critical]
            [ai.miniforge.resource-cleanup.interface :as cleanup]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} capture-start! [start!]
  ;; The sender's public reply is status only. Transfer critical failures through
  ;; the same private slot as handles, never through a durable record.
  (try+ (critical/call! start!)
        (catch Error fatal fatal)
        (catch InterruptedException interrupted interrupted)))

(defn- ^{:stratum 0} relinquish! [value]
  ;; If the caller has already left, the sender still owns the failure.
  (cond
    (instance? Throwable value) (cleanup/propagate! value)
    (::http/pending value) (transport/release! (::http/pending value))))

(defn- ^{:stratum 0} take-handle! [slot]
  ;; An interrupted caller must not block or throw while taking ownership.
  (first (reset-vals! slot ::closed)))

(defn ^{:stratum 0} observe! [observe-handle! handle]
  ;; The provider protocol records nil observation as an unknown outcome.
  (when-not (= ::uncertain handle) (observe-handle! handle)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} submit! [slot start!]
  (when (compare-and-set! slot ::waiting ::starting)
    (let [handle (capture-start! start!)]
      (when-not (compare-and-set! slot ::starting handle)
        (relinquish! handle))
      ::attempted)))

(defn- ^{:stratum 1} result! [slot reply]
  (let [handle (take-handle! slot)]
    (cond
      (instance? Throwable handle) (cleanup/propagate! handle)
      (= ::starting handle) ::uncertain
      (= ::waiting handle) (when (= :uncertain (get-in reply [:anomaly/data :launch/outcome])) ::uncertain)
      :else handle)))

(defn- ^{:stratum 1} abandon! [slot failure]
  (let [value (take-handle! slot)]
    (if (instance? Error value)
      (cleanup/after-failure! value (partial cleanup/propagate! failure))
      (cleanup/after-failure! failure (partial relinquish! value)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} start! [permit! start!]
  ;; The sender runs on another thread. Leave the caller's flag for settlement.
  (when-not (.isInterrupted (Thread/currentThread))
    (let [slot (atom ::waiting)]
      (try+ (result! slot (permit! (partial submit! slot start!)))
            (catch Object _ (abandon! slot (:throwable &throw-context)))))))

(comment ::a-late-handle-is-released-not-a-retry-or-proof-of-recall)
