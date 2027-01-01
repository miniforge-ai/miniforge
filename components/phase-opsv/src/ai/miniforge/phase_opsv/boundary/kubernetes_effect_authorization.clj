;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-effect-authorization
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.phase-opsv.boundary.kubernetes-forward-admission :as admission]
            [ai.miniforge.phase-opsv.boundary.kubernetes-grant-window :as window]
            [ai.miniforge.phase-opsv.boundary.kubernetes-launch-failure :as critical]
            [ai.miniforge.resource-cleanup.interface :as cleanup]
            [slingshot.slingshot :refer [try+ throw+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} authorize! [failure check!]
  ;; Sender replies are public status only. If the caller has left, the
  ;; sender still owns the error or interruption and must propagate it.
  (critical/call! check!
                  (fn [cause]
                    (if (compare-and-set! failure nil cause)
                      (admission/refused)
                      (cleanup/propagate! cause)))))

(defn- ^{:stratum 0} close! [failure]
  (when-let [cause (first (reset-vals! failure ::closed))]
    (cleanup/propagate! cause)))

(defn ^{:stratum 0} after-approval! [permit! defer! prepare-and-launch!]
  ;; This permit allows preparation only. Do not hold it during the second
  ;; durable read: launch-if-current! takes a fresh permit for the actual start.
  (let [approved? (volatile! false)
        approve! #(do (vreset! approved? true) ::prepare)
        result (try+ (critical/call! #(permit! approve!))
                     (catch Error error
                       (if @approved? (do (defer! error) nil) (throw+))))]
    (if (= ::prepare result) (prepare-and-launch!) result)))

(defn ^{:stratum 0} prepare! [current-context! runtime id expected record]
  (anomaly/let-ok [ctx (current-context! runtime)
                   current (grant/current (:authority-directory runtime) id)]
    (or (when (and (= (admission/snapshot ctx) (admission/snapshot expected))
                   current (= id (:grant/id current) (:effect/grant-id record)))
          (window/prepare-permit! runtime current record))
        (admission/refused))))

(defn ^{:stratum 0} with-permit!
  "Finish all grant reads before taking the publication monitor. Recheck
   policy and lifetime inside it. Never observe a provider response here."
  [runtime expected grant-permit! start!]
  (let [snapshot (admission/snapshot expected)]
    (grant-permit!
     (fn [live?]
       ((:current-context runtime)
        (fn [current]
          (when (and (= snapshot (admission/snapshot current)) (live?))
            (start!))))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} guarded-authorization! [failure prepare!]
  (anomaly/let-ok [permit! (authorize! failure prepare!)]
    (partial authorize! failure permit!)))

(defn ^{:stratum 1} prepare-launch! [current-context! runtime ctx record start!]
  (anomaly/let-ok [permit! (prepare! current-context! runtime (:effect/grant-id record) ctx record)]
    (partial with-permit! runtime ctx permit! start!)))

(defn ^{:stratum 1} call! [current-context! runtime issued ready record start!]
  (let [expected (:context ready)]
    (try+
      (anomaly/let-ok [grant-permit! (prepare! current-context! runtime (:grant/id issued) expected record)]
        (or (with-permit! runtime expected grant-permit! start!) (admission/refused)))
      (catch clojure.lang.ArityException _ (admission/refused)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} launch! [attempt! control prepare!]
  ;; Both the initial authority read and the final permit run on the sender.
  ;; Rethrow on the caller, where the transport still knows whether it started.
  (let [failure (atom nil)
        finish! (partial close! failure)
        result (try+ (attempt! control (partial guarded-authorization! failure prepare!))
                     (catch Object _ (cleanup/after-failure! (:throwable &throw-context) finish!)))]
    (finish!)
    result))

(comment ::one-exact-authority-check-with-code-owned-current-admission)
