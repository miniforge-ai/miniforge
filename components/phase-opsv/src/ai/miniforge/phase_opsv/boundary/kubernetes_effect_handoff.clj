;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-effect-handoff
  "A fatal preparation error must survive the handoff's attempt accounting."
  (:require [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-http :as http]
            [slingshot.slingshot :refer [throw+ try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} prepare! [fatal settings record]
  (try+ (http/prepare settings record)
    (catch InterruptedException _ (.interrupt (Thread/currentThread)) nil)
    (catch Exception _ nil)
    (catch Error error (vreset! fatal error) nil)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} launch! [fatal settings record]
  ;; After start! is entered a throw cannot establish non-submission.
  (some-> (prepare! fatal settings record) http/start!))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} call! [settings record dispatch observe! diagnostics]
  (let [fatal (volatile! nil)
        start! (partial launch! fatal settings record)
        result (effect/call-with-provider-handoff! dispatch start! observe! diagnostics)]
    (if-let [error @fatal] (throw+ error) result)))

(comment ::only-preparation-precedes-transport-ownership)
