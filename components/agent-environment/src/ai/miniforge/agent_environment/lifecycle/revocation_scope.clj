;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.agent-environment.lifecycle.revocation-scope
  "Ownership and scope checks for revoking environment provision authority."
  (:require [ai.miniforge.agent-environment.admission :as admission]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} owner-refusal [id acting grant]
  (let [scope (:grant/scope grant)
        tenant (:acting/tenant-id acting)]
    (cond
      (nil? grant) :anomalies.agent-environment/grant-absent
      (not= id (:grant/id grant)) :anomalies.agent-environment/grant-scope-mismatch
      (not= admission/provision-effect (:grant/effect-class grant)) :anomalies.agent-environment/grant-wrong-effect
      (not= (str (:acting/principal-id acting)) (:grant/principal grant))
      :anomalies.agent-environment/grant-wrong-principal
      (not= tenant (get scope :environment/tenant-id tenant))
      :anomalies.agent-environment/forged-tenant
      (not= scope (select-keys scope admission/provision-scope-keys))
      :anomalies.agent-environment/grant-scope-mismatch)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} retained-refusal [acting id grant request]
  (let [scope (:grant/scope grant)
        usage (:effect/scope (admission/provision-usage request))]
    (or (owner-refusal id acting grant)
        (when (not= scope (select-keys usage (keys scope)))
          :anomalies.agent-environment/grant-scope-mismatch)
        (when-not (inst? (:grant/revoked-at grant))
          :anomalies.agent-environment/grant-not-revoked))))

(comment (owner-refusal nil nil nil))
