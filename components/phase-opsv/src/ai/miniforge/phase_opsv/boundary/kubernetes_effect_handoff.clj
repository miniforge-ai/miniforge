;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-effect-handoff
  "Preserve fatal admission failures without reclassifying a transport start."
  (:require [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-http :as http]
            [ai.miniforge.phase-opsv.exception-policy :as exceptions]
            [slingshot.slingshot :refer [throw+ try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} submit! [stage prepared]
  (when (compare-and-set! stage ::admitting ::starting)
    (http/start! prepared)))

(defn- ^{:stratum 0} admit! [stage dispatch launch!]
  (try+ (dispatch launch!)
    (catch Error error
      (compare-and-set! stage ::admitting error)
      (throw+ error))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} launch! [stage settings record permit!]
  ;; Authority can lapse during preparation. After start! a throw cannot prove non-submission.
  (try+
    (when-let [prepared (http/prepare settings record)]
      (let [handle (permit! (partial submit! stage prepared))]
        ;; A busy grant lock returns an anomaly without calling submit!.
        (when (= ::starting @stage) handle)))
    (catch InterruptedException e
      (.interrupt (Thread/currentThread))
      (when (= ::starting @stage) (throw+ e)))
    (catch exceptions/nonfatal? _
      (when (= ::starting @stage) (throw+)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} call! [settings record dispatch observe! diagnostics permit!]
  (let [stage (atom ::admitting)
        admission (partial admit! stage dispatch)
        start! (partial launch! stage settings record permit!)
        result (effect/call-with-provider-handoff! admission start! observe! diagnostics)]
    (if (instance? Error @stage) (throw+ @stage) result)))

(comment ::fatal-errors-before-transport-survive-provider-accounting)
