;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.agent-environment.lifecycle.revocation
  "Enforce a retained provision grant's revocation on its current lease."
  (:require
   [ai.miniforge.agent-environment.admission :as admission]
   [ai.miniforge.agent-environment.controller :as controller]
   [ai.miniforge.agent-environment.lifecycle.cancellation :as cancellation]
   [ai.miniforge.agent-environment.lifecycle.support :as support]
   [ai.miniforge.agent-environment.receipt :as receipt]
   [ai.miniforge.agent-environment.refusal :as refusal]
   [ai.miniforge.anomaly.interface :as anomaly]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} owner-refusal [id acting grant]
  (cond
    (nil? grant) :anomalies.agent-environment/grant-absent
    (not= id (:grant/id grant)) :anomalies.agent-environment/grant-scope-mismatch
    (not= admission/provision-effect (:grant/effect-class grant)) :anomalies.agent-environment/grant-wrong-effect
    (not= (str (:acting/principal-id acting)) (:grant/principal grant))
    :anomalies.agent-environment/grant-wrong-principal
    (not= (:acting/tenant-id acting) (get-in grant [:grant/scope :environment/tenant-id]))
    :anomalies.agent-environment/forged-tenant
    (not (uuid? (get-in grant [:grant/scope :environment/run-id])))
    :anomalies.agent-environment/grant-scope-mismatch))

(defn- ^{:stratum 0} as-refusal [reason]
  (if (anomaly/anomaly? reason) reason (some-> reason (refusal/reason-anomaly {}))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} owned-grant! [c acting id]
  (anomaly/let-ok [stored (support/live-grant c id)
                   _ (as-refusal (owner-refusal id acting stored))]
    stored))

(defn- ^{:stratum 1} check! [c acting id lease]
  (anomaly/let-ok [_ (as-refusal (admission/tenant-refusal acting (:lease/tenant-id lease)))
                   {:keys [entry refusal]} (support/entry-check c :environment/cancel acting lease)
                   _ (as-refusal refusal)
                   _ (as-refusal (when (not= id (:entry/grant-id entry))
                                   :anomalies.agent-environment/grant-scope-mismatch))
                   grant (support/live-grant c id)
                   _ (as-refusal (or (owner-refusal id acting grant)
                                     (when (not= (:lease/run-id lease) (get-in grant [:grant/scope :environment/run-id]))
                                       :anomalies.agent-environment/grant-scope-mismatch)
                                     (when-not (inst? (:grant/revoked-at grant))
                                       :anomalies.agent-environment/grant-not-revoked)))]
    grant))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} enforce! [c acting id lease]
  (controller/finish! c (receipt/lease-subject acting lease) :environment/cancel
                      (anomaly/let-ok [grant (check! c acting id lease)
                                       stopped (cancellation/stop! c lease true)]
                        (assoc stopped :call/reason (:grant/revocation-reason grant)))))

(comment (enforce! nil nil nil nil))
