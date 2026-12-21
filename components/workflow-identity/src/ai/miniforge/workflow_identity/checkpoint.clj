;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow-identity.checkpoint
  "Controller-side checkpoint authentication. No path resolution or live authority."
  (:require [ai.miniforge.runtime-signing.interface :as signing]
            [ai.miniforge.workflow-identity.binding :as binding]
            [ai.miniforge.workflow-identity.schema :as schema]
            [ai.miniforge.workflow-identity.seal :as seal]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} known-fields? [manifest]
  (and (= 2 (:checkpoint/format-version manifest))
       (boolean? (get manifest :pinned? false))
       (every? #{:checkpoint/format-version :checkpoint/generation :checkpoint/digests :record/binding
                 :workflow/id :workflow/identity-digest :workflow/attempt-id :authority/fence-generation
                 :workflow/workflow-id :workflow/workflow-version :workflow/spec-path :workflow/spec-hash
                 :workflow/backend :workflow/started-at :workflow/last-checkpoint-at :workflow/status
                 :workflow/phases-completed :workflow/phase-checkpoints :workflow/workspace-checkpoints
                 :workflow/machine-state :workflow/machine-snapshot-path :execution/mode :pinned?}
               (keys manifest))))

(defn- ^{:stratum 0} references [manifest]
  (let [{:workflow/keys [phases-completed phase-checkpoints workspace-checkpoints
                         machine-snapshot-path spec-path]} manifest]
    (when (and (vector? phases-completed) (every? keyword? phases-completed)
               (map? phase-checkpoints) (vector? workspace-checkpoints)
               (= (count phases-completed) (count phase-checkpoints))
               (= (set phases-completed) (set (keys phase-checkpoints))))
      (let [paths (concat [spec-path machine-snapshot-path] (vals phase-checkpoints) workspace-checkpoints)]
        (when (and (every? schema/text? paths) (= (count paths) (count (set paths))))
          (set paths))))))

(defn- ^{:stratum 0} matches? [{:keys [controller expected envelope owner]} manifest]
  (when-let [claims (seal/verified-claims controller expected envelope)]
    (and (schema/closed? (merge binding/run-fields binding/attempt-fields) owner)
         (= owner (select-keys manifest (keys owner)))
         (= (select-keys owner (keys binding/run-fields)) (select-keys expected (keys binding/run-fields)))
         (= (:workflow/spec-digest claims) (:workflow/spec-hash manifest))
         (= (:workflow/definition-id claims) (:workflow/workflow-id manifest))
         (= (:workflow/definition-version claims) (:workflow/workflow-version manifest))
         (= (:execution/mode claims) (:execution/mode manifest))
         (uuid? (:checkpoint/generation manifest))
         (schema/instant-text? (:workflow/started-at manifest))
         (schema/instant-text? (:workflow/last-checkpoint-at manifest))
         (schema/text? (:workflow/backend manifest))
         (keyword? (:workflow/machine-state manifest))
         (contains? #{:queued :running :paused :blocked :completed :failed :cancelled}
                    (:workflow/status manifest)))))

(defn- ^{:stratum 0} reference [manifest]
  {:checkpoint/generation (:checkpoint/generation manifest)
   :checkpoint/digest (seal/digest (signing/canonical-bytes manifest))})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} checked-content [context manifest files]
  (when (and (map? manifest) (known-fields? manifest) (map? files) (matches? context manifest)
             (= (references manifest) (set (keys files))) (every? bytes? (vals files)))
    (let [copies (update-vals files (fn [^bytes data] (aclone data)))
          digests (update-vals copies seal/digest)]
      (when (= (:workflow/spec-hash manifest) (get digests (:workflow/spec-path manifest)))
        {:copies copies :digests digests}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} prepare [{:keys [controller owner] :as context} draft files]
  (when-let [{:keys [digests]} (checked-content context draft files)]
    (when-not (contains? draft :checkpoint/digests)
      (let [id (str (:checkpoint/generation draft))
            record (assoc draft :checkpoint/digests digests)]
        (when-let [manifest (binding/bind-record controller owner :checkpoint/manifest id record)]
          {:manifest manifest :reference (reference manifest)})))))

(defn ^{:stratum 2} verify [{:keys [controller owner] :as context} selected manifest files]
  (let [id (str (:checkpoint/generation manifest))]
    (when (and (map? manifest) (binding/record-valid? controller owner :checkpoint/manifest id manifest)
               (= selected (reference manifest)))
      (when-let [{:keys [copies digests]} (checked-content context manifest files)]
        (when (= digests (:checkpoint/digests manifest))
          copies)))))

(comment (verify {} {} {} {}))
