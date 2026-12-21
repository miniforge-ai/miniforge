;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-load-creation-execution
  "API surface class 1: governed inert Pod creation, never gate release or whole-trial success."
  (:require [ai.miniforge.phase-opsv.boundary.kubernetes-effect-handoff :as handoff]
            [ai.miniforge.phase-opsv.boundary.kubernetes-forward-execution :as execution]
            [ai.miniforge.phase-opsv.boundary.kubernetes-grant-issuer :as issuer]
            [ai.miniforge.phase-opsv.boundary.kubernetes-forward-dispatch :as dispatch]
            [ai.miniforge.phase-opsv.boundary.kubernetes-load-creation-admission :as admission]
            [ai.miniforge.phase-opsv.boundary.kubernetes-load-provider :as native]
            [ai.miniforge.phase-opsv.exception-policy :as exceptions]
            [ai.miniforge.phase-opsv.kubernetes-load-outcome :as outcome]
            [ai.miniforge.phase-opsv.kubernetes-forward-operation :as kind]
            [ai.miniforge.phase-opsv.kubernetes-load-creation-schema :as input]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} preflight! [interrupted? input record dispatch]
  (try+
    (let [prepared (native/prepare-handoff (:creation/provider input) record dispatch)]
      (if (fn? prepared) prepared :load/provider-rejected))
    (catch InterruptedException _ (vreset! interrupted? true) :load/preflight-interrupted)
    (catch exceptions/nonfatal? _ :load/preflight-unavailable)))

(def ^{:stratum 0 :private true} operation
  (kind/definition input/Input
    :effect-id input/effect-id
    :readiness admission/readiness!
    :prepare admission/prepare!
    :issue issuer/forward!
    :invoke dispatch/admit-forward!
    :track-transaction dispatch/track-transaction!
    :material [:native-load-creation-readiness :opsv-verification-report :opsv/native-load-creation-readiness]
    :observation-key :target/observation))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} create-pod! [interrupted? permit! ctx input record dispatch]
  (let [launch! (preflight! interrupted? input record dispatch)]
    (cond
      (handoff/defer-interruption! interrupted?) (outcome/refused :load/preflight-interrupted)
      (keyword? launch!) (outcome/refused launch!)
      :else (try+ (launch! (partial permit! ctx record))
              (finally (handoff/defer-interruption! interrupted?))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} create! [runtime input]
  (let [interrupted? (volatile! false)
        permit! (partial dispatch/launch-if-current! runtime)
        creation (assoc operation :native (partial create-pod! interrupted? permit!))]
    (try+
      (execution/execute-forward! creation runtime input)
      (finally (when @interrupted? (.interrupt (Thread/currentThread)))))))

(comment
  (create! {} {}))
