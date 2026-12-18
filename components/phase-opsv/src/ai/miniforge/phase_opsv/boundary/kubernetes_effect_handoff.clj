;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-effect-handoff
  "Preserve fatal admission failures without reclassifying a transport start."
  (:require [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-http :as http]
            [slingshot.slingshot :refer [throw+ try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} prepare! [settings record blocked?]
  (try+ (let [prepared (http/prepare settings record)]
          (when (and prepared (not (blocked?))) prepared))
    (catch InterruptedException _ (.interrupt (Thread/currentThread)) nil)
    (catch Exception _ nil)))

(defn- ^{:stratum 0} admit! [stage dispatch launch!]
  (try+ (dispatch launch!)
    (catch Error error
      (when (= ::admitting @stage) (vreset! stage error))
      (throw+ error))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} launch! [stage settings record blocked?]
  ;; Authority can lapse during preparation. After start! a throw cannot prove non-submission.
  (when-let [prepared (prepare! settings record blocked?)]
    (vreset! stage ::starting)
    (http/start! prepared)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} call! [settings record dispatch observe! diagnostics blocked?]
  (let [stage (volatile! ::admitting)
        admission (partial admit! stage dispatch)
        start! (partial launch! stage settings record blocked?)
        result (effect/call-with-provider-handoff! admission start! observe! diagnostics)]
    (if (instance? Error @stage) (throw+ @stage) result)))

(comment ::fatal-errors-before-transport-survive-provider-accounting)
