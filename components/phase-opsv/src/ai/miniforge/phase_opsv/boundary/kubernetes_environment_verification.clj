;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-environment-verification
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.phase-opsv.boundary.kubernetes-environment-comparison-reporting :as comparison]
            [ai.miniforge.phase-opsv.boundary.kubernetes-verification-preparation :as native]
            [ai.miniforge.phase-opsv.boundary.retained-preparation :as original]
            [ai.miniforge.phase-opsv.boundary.retained-recovery-plan :as recovery]
            [ai.miniforge.phase-opsv.boundary.verification-reporting :as reporting]
            [ai.miniforge.phase-opsv.exception-policy :as exceptions]
            [ai.miniforge.phase-opsv.kubernetes-environment-verification :as model]
            [ai.miniforge.phase-opsv.kubernetes-replica-proposal :as target]
            [ai.miniforge.phase-opsv.messages :as msg]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} refused [definition category]
  (anomaly/anomaly category (msg/ts (:refusal-key definition)) {}))

(defn- ^{:stratum 0} observe! [definition input]
  (let [load (get-in input [:recovery/input :load])
        provider (dissoc (get input (:provider-key definition)) :kubernetes/context)]
    (anomaly/let-ok [acquired (native/observe! provider (:declaration load) (:request load) (:stage definition))]
      (model/observation acquired))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} admit-input [definition ctx input]
  (anomaly/let-ok [_bounded (reporting/admit input)]
    (when-not ((:valid-arguments? definition) [ctx input])
      (refused definition :invalid-input))))

(defn- ^{:stratum 1} admit-target [definition input plan]
  (when-not (target/provider-for-plan? (get input (:provider-key definition)) plan)
    (refused definition :conflict)))

(defn- ^{:stratum 1} publish! [definition ctx input admitted original]
  (comparison/publish! (:compare definition) ctx input admitted original
                       (observe! definition input) (:material definition)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} verify! [definition ctx input]
  (try+
    (when (.isInterrupted (Thread/currentThread)) (throw (InterruptedException.)))
    (anomaly/let-ok [_admitted (admit-input definition ctx input)
                     admitted (recovery/read! ctx (:recovery/input input) (:recovery/artifact-ref input))
                     baseline (original/read! ctx (get-in input [:recovery/input :load :request])
                                              (get-in input [:recovery/input :load :comparison/artifact-ref]))
                     _target (admit-target definition input (:recovery/plan admitted))]
      (publish! definition ctx input admitted baseline))
    (catch InterruptedException interrupted
      (.interrupt (Thread/currentThread)) (throw interrupted))
    (catch exceptions/nonfatal? _ (refused definition :unavailable))))
