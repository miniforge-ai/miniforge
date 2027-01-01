;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-permit-release-fixtures
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-audit :as audit]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-http :as http]
            [ai.miniforge.phase-opsv.boundary.kubernetes-forward-dispatch :as dispatch]
            [ai.miniforge.phase-opsv.kubernetes-forward-execution-fixtures :as forward]
            [ai.miniforge.phase-opsv.kubernetes-forward-execution-wire-fixtures :as wire]
            [ai.miniforge.phase-opsv.kubernetes-replica-trial-execution-fault-fixtures :as faults]
            [clojure.test :refer [is]]
            [slingshot.slingshot :refer [throw+ try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} refuse-settlement! [mode commit! dir id issued lookup clock invoke!]
  ;; A JVM object cannot round-trip through EDN. Refuse the real transition after the provider reports.
  (let [unwritable #(assoc (invoke! %) :effect/observed (Object.))
        result (commit! dir id issued lookup clock unwritable)]
    (is (anomaly/anomaly? result))
    (if (= :throw mode) (throw (java.io.IOException.)) result)))

(defn ^{:stratum 0} start-at! [expired? starts submit! prepared]
  (swap! starts inc)
  (submit! (cond-> prepared expired? (assoc ::http/until (System/nanoTime)))))

(defn ^{:stratum 0} fail-after! [permit! failure & args]
  (apply permit! args)
  (throw+ failure))

(defn- ^{:stratum 0} audit-until-disposal! [record! pending interruption & args]
  (cond
    (not (and interruption (.isCancelled pending))) (apply record! args)
    (instance? InterruptedException interruption) (throw+ interruption)
    :else interruption))

(defn- ^{:stratum 0} capture! [invoke!]
  (faults/capture-interruption! #(try+ (invoke!) (catch AssertionError error error))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} release-fault! [execute! fixture pending fatal interruption]
  (let [fail! (partial fail-after! dispatch/launch-if-current! fatal)
        audit! (partial audit-until-disposal! audit/record! pending interruption)]
    (with-redefs [dispatch/launch-if-current! fail! audit/record! audit!]
      (wire/with-response execute! fixture pending (constantly nil) capture!))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} submitted! [execute! mutations id interruption {:keys [host/runtime] :as fixture}]
  (let [pending (java.util.concurrent.CompletableFuture.)
        fatal (AssertionError.)
        [[error interrupted?] calls] (release-fault! execute! fixture pending fatal interruption)
        record (effect/read-record (:effects-directory runtime) id)]
    (is (identical? fatal error))
    (is (= (instance? InterruptedException interruption) interrupted?))
    (is (= 1 (count (mutations calls))))
    (is (.isCancelled pending))
    (is (= (cond-> [:proposed :committing] (not interruption) (conj :unknown-outcome))
           (mapv :opsv/effect-state (forward/dispositions fixture))))
    (is (= :unknown-outcome (:effect/state record)))
    [(vec (.getSuppressed fatal)) (grant/current (:authority-directory runtime) (:effect/grant-id record))]))

(comment ::post-submission-accounting)
