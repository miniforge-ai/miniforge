;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-forward-dispatch
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-audit :as audit]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-authorization :as authority]
            [ai.miniforge.phase-opsv.boundary.kubernetes-forward-admission :as admission]
            [ai.miniforge.phase-opsv.boundary.kubernetes-forward-readiness :as readiness]
            [ai.miniforge.phase-opsv.messages :as msg]
            [ai.miniforge.phase-opsv.run-control :as control]
            [slingshot.slingshot :refer [try+ throw+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} launch-if-current! [runtime ctx record start!]
  (let [grant-permit! (authority/prepare! admission/current-context! runtime (:effect/grant-id record) ctx record)]
    (when (fn? grant-permit!)
      (authority/with-permit! runtime ctx grant-permit! #(when-not (control/stopped? (:control runtime)) (start!))))))

(defn- ^{:stratum 0} refused [failure]
  {:effect/outcome :failed
   :effect/failure (msg/ts :experiment/native-start-refused)
   :effect/observed {:opsv/dispatch-refusal failure}})

(defn- ^{:stratum 0} call-unless-stopped! [runtime operation]
  (if (control/stopped? (:control runtime)) (admission/refused) (operation)))

(defn- ^{:stratum 0} capture-exit [operation]
  (try+ (operation)
        (catch Object _ (:throwable &throw-context))))

(defn- ^{:stratum 0} prepare-dispatch! [kind runtime prepared input record]
  (try+
    (anomaly/let-ok [_committing (audit/record! (:context prepared) (:effects-directory runtime)
                                                (:effect/id record) (:decision prepared))
                     observed ((:readiness kind) runtime input)
                     ready ((:admit kind) (assoc observed :proposal (:effect/proposal record)))
                     _retained (readiness/retain! kind ready record)]
      ready)
    (catch clojure.lang.ArityException _ (admission/refused))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} track-transaction! [runtime operation]
  ;; Relay failures after the counter unwinds so transaction cleanup sees the original cause.
  (let [result (control/at-boundary! (:control runtime) (partial capture-exit operation))]
    (if (instance? Throwable result) (throw+ result) result)))

(defn ^{:stratum 1} invoke! [runtime issued ready record operation]
  ;; Only forward work must preserve one snapshot from proposal through launch.
  (if (= (:prepared-snapshot ready) (admission/snapshot (:context ready)))
    (let [current-operation (partial call-unless-stopped! runtime operation)]
      (authority/call! admission/current-context! runtime issued ready record current-operation))
    (admission/refused)))

(defn ^{:stratum 1} dispatch! [kind runtime issued prepared input record operation]
  (let [result (anomaly/let-ok [ready (prepare-dispatch! kind runtime prepared input record)]
                 (let [bound (assoc ready :prepared-snapshot (admission/snapshot (:context prepared)))]
                   ((:invoke kind) runtime issued bound record operation)))]
    (if (anomaly/anomaly? result) (refused result) result)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} admit-forward! [defer! runtime issued ready record prepare-and-launch!]
  ;; This permit allows preparation only. Do not hold it during the second
  ;; durable read: launch-if-current! takes a fresh permit for the actual start.
  (let [approved? (volatile! false)
        approve! #(do (vreset! approved? true) ::prepare)
        result (try+ (invoke! runtime issued ready record approve!)
                     (catch Error error
                       (if @approved? (do (defer! error) nil) (throw+))))]
    (if (= ::prepare result) (prepare-and-launch!) result)))

(comment
  (admission/snapshot {}))
