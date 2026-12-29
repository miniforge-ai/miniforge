;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.rewind
  "Build a new active generation without rewriting the original artifacts."
  (:require [ai.miniforge.workflow-identity.interface.generations :as generations])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} before [completed phase]
  (when (and (keyword? phase) (not= :workflow/no-phase phase) (some #{phase} completed))
    (vec (take-while #(not= phase %) completed))))

(defn- ^{:stratum 0} workspace-prefix? [old kept]
  (and (vector? kept) (= kept (vec (take (count kept) old)))))

(defn- ^{:stratum 0} copies [files]
  (update-vals files (fn [^bytes data] (aclone data))))

(defn- ^{:stratum 0} next-manifest [manifest kept timestamp state workspaces]
  (-> manifest
      (dissoc :checkpoint/generation :record/binding :checkpoint/digests)
      (assoc :workflow/phases-completed kept
             :workflow/last-checkpoint-at (str timestamp)
             :workflow/status :paused
             :workflow/machine-state state
             :workflow/workspace-checkpoints workspaces)
      (update :workflow/phase-checkpoints select-keys kept)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} candidate [{:keys [manifest files]} kept timestamp rebuilt]
  (let [{:keys [state snapshot workspaces]} rebuilt]
    (when (and (= #{:state :snapshot :workspaces} (set (keys rebuilt)))
               (keyword? state) (bytes? snapshot) (pos? (alength ^bytes snapshot))
               (instance? Instant timestamp)
               (workspace-prefix? (:workflow/workspace-checkpoints manifest) workspaces))
      (let [draft (next-manifest manifest kept timestamp state workspaces)
            paths (concat [(:workflow/spec-path draft)] workspaces (vals (:workflow/phase-checkpoints draft)))
            active (assoc (select-keys files paths) (:workflow/machine-snapshot-path draft)
                          (aclone ^bytes snapshot))]
        {:draft draft :files active}))))

(defn- ^{:stratum 1} source [{:keys [controller read-checkpoint!]} owner selection phase]
  (let [{:keys [manifest] :as current}
        (generations/load-current controller (:workflow/id owner) read-checkpoint!)
        kept (before (:workflow/phases-completed manifest) phase)]
    (when (and kept (= selection (:selection current)) (= owner (:producer selection)))
      (assoc current :kept kept))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} rebuild [{:keys [clock rebuild-snapshot validate-rewind?] :as host}
                             {:keys [owner selection claims]} phase]
  (when-let [{:keys [manifest files kept] :as current} (source host owner selection phase)]
    (let [rebuilt (rebuild-snapshot claims manifest (copies files) phase kept)
          {:keys [draft files] :as result} (candidate current kept (clock) rebuilt)]
      (when (and result (true? (validate-rewind? claims draft (copies files) phase)))
        result))))

(comment ::verified-prefix)
