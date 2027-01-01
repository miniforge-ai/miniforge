;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-provider-handoff
  "Only the one-shot submission belongs inside the dispatch permit."
  (:require [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-handoff :as handoff]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-http :as http]
            [ai.miniforge.phase-opsv.boundary.kubernetes-launch-failure :as critical]
            [ai.miniforge.phase-opsv.kubernetes-effect-outcome :as outcome]
            [ai.miniforge.phase-opsv.kubernetes-provider-runtime :as provider]
            [ai.miniforge.phase-opsv.exception-policy :as exceptions]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} synchronous! [dispatch settings record accepted-statuses report refused diagnostics]
  (effect/call-with-provider-dispatch! dispatch
                                       (partial http/send! settings record accepted-statuses report refused) diagnostics))

(defn- ^{:stratum 0} prepare-launch [dispatch settings record accepted-statuses report refused diagnostics]
  (partial handoff/call! settings record dispatch
           #(report record (http/observe! settings % accepted-statuses))
           (assoc diagnostics :dispatch/not-submitted-message (:effect/failure (refused)))))

(defn- ^{:stratum 0} prepare-request [settings record]
  (try+ (critical/call! #(http/prepare settings record))
        (catch InterruptedException _ (.interrupt (Thread/currentThread)) nil)
        (catch exceptions/nonfatal? _ nil)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} prepare-recovery! [native defer! ctx input record dispatch]
  ;; Reconstruction can build a launch function but cannot run it.
  (try+ (critical/call! #(native prepare-launch (provider/from-input ctx input) record dispatch))
        (catch InterruptedException _
          (.interrupt (Thread/currentThread))
          (outcome/failure :failed :recovery/preflight-interrupted))
        (catch Error error
          (defer! error)
          (outcome/failure :failed :recovery/preflight-unavailable))))

(defn ^{:stratum 1} dispatch! [dispatch settings record accepted-statuses report refused diagnostics]
  (if-let [prepared (prepare-request settings record)]
    (effect/call-with-provider-handoff!
     dispatch (partial http/start! prepared)
     #(report record (http/observe! settings % accepted-statuses))
     (assoc diagnostics :dispatch/not-submitted-message (:effect/failure (refused))))
    (refused)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} compensate! [native interrupted? permit! defer! ctx input record dispatch]
  (try+
    (let [launch! (prepare-recovery! native defer! ctx input record dispatch)]
      (if (fn? launch!) (launch! (partial permit! ctx record) defer!) launch!))
    (finally (handoff/defer-interruption! interrupted?))))

(comment ::only-preparation-failures-are-certain-before-dispatch)
