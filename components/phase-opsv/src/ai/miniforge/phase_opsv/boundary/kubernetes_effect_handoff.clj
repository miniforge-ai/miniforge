;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-effect-handoff
  "Preserve fatal failures without losing the transport's submission status."
  (:require [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.phase-opsv.boundary.kubernetes-launch :as launch]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-http :as http]
            [ai.miniforge.phase-opsv.boundary.kubernetes-launch-failure :as critical]
            [ai.miniforge.phase-opsv.exception-policy :as exceptions]
            [slingshot.slingshot :refer [throw+ try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} defer-interruption! [interrupted?]
  (when (Thread/interrupted) (vreset! interrupted? true))
  @interrupted?)

(defn- ^{:stratum 0} preflight! [prepare! defer! interrupted? interrupted unavailable]
  ;; Only preparation is inside this catch. It cannot submit the mutation.
  (try+ (critical/call! prepare!)
        (catch InterruptedException _ (vreset! interrupted? true) interrupted)
        (catch Error fatal (defer! fatal) unavailable)
        (catch exceptions/nonfatal? _ unavailable)))

(defn- ^{:stratum 0} preserve-fatal! [stage defer! operation value]
  (try+ (critical/call! #(operation value))
        (catch Error error
          ;; Once submission is possible the provider must settle uncertainty first.
          (if (#{::starting ::submitted} @stage)
            (defer! error)
            (reset! stage error))
          (throw+ error))))

(defn- ^{:stratum 0} submit! [stage prepared]
  (when (compare-and-set! stage ::admitting ::starting)
    (let [handle (http/start! prepared)]
      (reset! stage (if handle ::submitted ::not-submitted))
      handle)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} launch-interruptibly! [launch! permit! defer! interrupted?]
  (try+ (launch! permit! defer!)
        (finally (defer-interruption! interrupted?))))

(defn- ^{:stratum 1} launch! [stage settings record permit! defer!]
  ;; Authority can lapse during preparation. Only a normal nil return proves no submission after entering start!.
  (try+
    (when-let [prepared (critical/call! #(http/prepare settings record))]
      (try+ (launch/start! permit! (partial submit! stage prepared))
            (finally (compare-and-set! stage ::admitting ::not-submitted))))
    (catch Error error
      ;; Preparation failed or start! returned nil. A throwing start! remains uncertain.
      (if (#{::admitting ::not-submitted} @stage) (do (defer! error) nil) (throw+)))
    (catch InterruptedException e
      (.interrupt (Thread/currentThread))
      (when (#{::starting ::submitted} @stage) (throw+ e)))
    (catch exceptions/nonfatal? _
      (when (#{::starting ::submitted} @stage) (throw+)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} dispatch-after-preflight! [prepare! permit! defer! interrupted? refuse! interrupted unavailable]
  (let [launch! (preflight! prepare! defer! interrupted? interrupted unavailable)]
    (cond
      (defer-interruption! interrupted?) (refuse! interrupted)
      (keyword? launch!) (refuse! launch!)
      :else (launch-interruptibly! launch! permit! defer! interrupted?))))

(defn ^{:stratum 2} call! [settings record dispatch observe! diagnostics permit! defer!]
  (let [stage (atom ::admitting)
        protect #(partial preserve-fatal! stage defer! %)
        start! (partial launch! stage settings record permit! defer!)
        observe (partial launch/observe! observe!)
        result (effect/call-with-provider-handoff! (protect dispatch) start! (protect observe) diagnostics)]
    (if (instance? Error @stage) (throw+ @stage) result)))

(comment ::fatal-errors-before-transport-survive-provider-accounting)
