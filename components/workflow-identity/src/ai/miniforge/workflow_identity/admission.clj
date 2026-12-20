;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow-identity.admission
  "Trusted inputs are resolved by controller ports. Request data cannot install those ports."
  (:require [ai.miniforge.workflow-identity.registration :as registration]
            [ai.miniforge.workflow-identity.inputs :as inputs]
            [ai.miniforge.workflow-identity.schema :as schema]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} mode-claims [request resolution]
  (case (get request :execution/mode :governed)
    :governed {:execution/mode :governed :execution/isolation :capsule
               :execution/allowed-runtime-classes (:execution/allowed-runtime-classes resolution)}
    :local (when (true? (:execution/local-permitted? resolution))
             {:execution/mode :local :execution/isolation :host :execution/allowed-runtime-classes #{:worktree}})
    nil))

(defn- ^{:stratum 0} definition-claims [resolution]
  (let [definition (get-in resolution [:inputs :workflow/definition])]
    {:workflow/definition-id (:workflow/id definition)
     :workflow/definition-version (:workflow/version definition)}))

(defn ^{:stratum 0} load-admission
  "Independently verify the protected identity and all six retained inputs. No live authority."
  [controller id]
  (let [signed (registration/lookup controller id)]
    (when-let [copies (and signed (inputs/verified-copies controller (:identity/claims signed)))]
      {:identity signed :snapshots copies})))

(defn- ^{:stratum 0} resolution-for [{:keys [resolve-inputs authorize?] :as controller} request actor]
  (when (and (registration/qualified? controller) (fn? resolve-inputs) (fn? authorize?)
             (map? request) (uuid? (:workflow/id request))
             (not (contains? request :identity/recovery-of)))
    (resolve-inputs request actor)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} resolved-claims [controller request resolution snapshots]
  (merge (select-keys controller [:tenant/id :authority/root-id])
         (select-keys resolution [:principal/id :policy/revision])
         (select-keys request [:workflow/id])
         (definition-claims resolution)
         (mode-claims request resolution)
         (inputs/hashes snapshots)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} admit!
  "Issue a fresh identity only after pinning every admitted input. :resolve-inputs authenticates
   the actor, resolves exact revisions and enforces task and policy restrictions in the controller."
  [controller request actor]
  (let [resolution (resolution-for controller request actor)
        snapshots (inputs/freeze (:inputs resolution))
        claims (when snapshots (resolved-claims controller request resolution snapshots))]
    (when (and (schema/claims? claims)
               (true? ((:authorize? controller) :admit claims nil actor))
               (inputs/retain! controller claims snapshots))
      (registration/register! controller claims))))

(comment (admit! {} {} nil))
