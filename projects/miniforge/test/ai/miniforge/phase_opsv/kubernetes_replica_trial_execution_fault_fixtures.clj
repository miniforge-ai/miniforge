;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-replica-trial-execution-fault-fixtures
  (:require [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.phase-opsv.boundary.kubernetes-replica-provider :as provider]
            [ai.miniforge.phase-opsv.kubernetes-capture-test-support :as capture]
            [ai.miniforge.phase-opsv.kubernetes-effect-publication-fault-fixtures :as publication]
            [ai.miniforge.phase-opsv.kubernetes-forward-execution-fixtures :as forward]
            [ai.miniforge.phase-opsv.kubernetes-inventory-fixtures :as inventory]
            [ai.miniforge.phase-opsv.kubernetes-replica-trial-execution-fixtures :as fixtures]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} concurrent-revision
  "A benign resource update still changes the exact conditional patch payload."
  "concurrently-updated-revision")

(defn- ^{:stratum 0} admitted? [fixture]
  (= :committing (:opsv/effect-state (last (forward/dispositions fixture)))))

(defn- ^{:stratum 0} claimed? [{:keys [host/runtime request]}]
  (= :committing (:effect/state (effect/read-record (:effects-directory runtime) (:effect/id request)))))

(defn- ^{:stratum 0} changed-response! [ready? path value reply! fixture routes calls options]
  (let [current (if (ready? fixture) (assoc-in routes path value) routes)]
    (reply! current calls options)))

(defn ^{:stratum 0} execute-with-publication-failure [fixture]
  (publication/execute fixtures/execute :native-replica-trial-readiness fixture))

(defn ^{:stratum 0} capture-interruption! [invoke!]
  (try
    [(invoke!) (.isInterrupted (Thread/currentThread))]
    (finally (Thread/interrupted))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} execute-with-preflight-fault [fault fixture]
  (with-redefs [provider/prepare-handoff (fn [_ _ _] (fault))]
    (capture-interruption! (partial fixtures/execute fixture))))

(defn- ^{:stratum 1} execute-with-change [ready? path value fixture]
  (let [reply! capture/reply!]
    (with-redefs [capture/reply! (partial changed-response! ready? path value reply! fixture)]
      (fixtures/execute fixture))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} execute-with-drift [path value fixture]
  (execute-with-change admitted? path value fixture))

(defn ^{:stratum 2} execute-with-revision-change [fixture]
  (execute-with-change claimed? [inventory/deployment-path "metadata" "resourceVersion"] concurrent-revision fixture))

(defn ^{:stratum 2} execute-with-count-change [count-after-claim fixture]
  (execute-with-change claimed? [inventory/deployment-path "spec" "replicas"] count-after-claim fixture))

(comment ::fault-injection-and-observation-delegate-to-the-real-producers)
