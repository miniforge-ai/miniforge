;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.workflow.checkpoint-recovery
  "Pin the current committed checkpoint without restoring any execution state."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.config.interface :as config]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.workflow.boundary.checkpoint-directory :as directory]
            [ai.miniforge.workflow.boundary.checkpoint-recovery-files :as files]
            [ai.miniforge.workflow.checkpoint-store-lock :as lock]
            [ai.miniforge.workflow.checkpoint-store-paths :as paths]
            [ai.miniforge.workflow.schemas :as schemas]
            [babashka.fs :as fs]
            [malli.core :as m]
            [slingshot.slingshot :refer [try+]])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} complete-manifest? [id manifest]
  (let [completed (:workflow/phases-completed manifest)
        declared (:workflow/phase-checkpoints manifest)]
    (and (m/validate schemas/CheckpointManifest manifest)
         (= id (:workflow/id manifest))
         (= (count completed) (count declared) (count (set completed)))
         (= (set completed) (set (keys declared))))))

(defn- ^{:stratum 0} phase-digest! [run-dir manifest digests phase]
  (let [path (get-in manifest [:workflow/phase-checkpoints phase])
        identity-keys [:workflow/id :workflow/workflow-id :workflow/workflow-version]
        result (when (files/generation-id run-dir path phase) (files/read! path))
        [record digest] (when (vector? result) result)]
    (cond
      (anomaly/anomaly? result) (reduced result)
      (and (= phase (:workflow/phase record))
           (map? (:phase/result record))
           (= (select-keys manifest identity-keys) (select-keys record identity-keys)))
      (conj digests digest)
      :else (reduced (files/refused :conflict)))))

(defn- ^{:stratum 0} load-snapshot! [run-dir {:keys [workflow/machine-snapshot-path]}]
  (if-let [id (files/generation-id run-dir machine-snapshot-path nil)]
    (anomaly/let-ok [[snapshot digest] (files/read! machine-snapshot-path)]
      [id snapshot digest])
    (files/refused :conflict)))

(defn- ^{:stratum 0} same-root! [root expected]
  (anomaly/let-ok [current (durability/resolve-qualified-root root)]
    (if (= expected current) current (files/refused :unavailable))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} read-committed! [root id]
  (let [run-dir (directory/exact-existing! (paths/workflow-checkpoint-dir root id))]
    (anomaly/let-ok [[manifest manifest-hash] (files/read! (fs/path run-dir paths/manifest-filename))
                     _manifest (if (complete-manifest? id manifest)
                                 manifest (files/refused :conflict))
                     [generation snapshot snapshot-hash] (load-snapshot! run-dir manifest)
                     hashes (reduce (partial phase-digest! run-dir manifest)
                                    [manifest-hash snapshot-hash] (:workflow/phases-completed manifest))]
      (if (and (m/validate schemas/MachineSnapshot snapshot)
               (= [id (:workflow/workflow-id manifest) (:workflow/workflow-version manifest)]
                  ((juxt :execution/id :execution/workflow-id :execution/workflow-version) snapshot)))
        ;; Fixed-width record hashes in manifest order bind file boundaries without reprinting EDN.
        (let [digest (config/sha256-hex (apply str hashes))
              recorded-at (Instant/parse (:workflow/last-checkpoint-at manifest))]
          {:workflow/id id
           :checkpoint/generation generation
           :checkpoint/content-hash digest
           :checkpoint/recorded-at recorded-at})
        (files/refused :conflict)))))

(defn- ^{:stratum 1} inspect-locked! [root resolved inspect!]
  (anomaly/let-ok [_current (same-root! root resolved)
                   reference (inspect!)
                   _still-current (same-root! root resolved)]
    reference))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} current-published-reference! [root id]
  (try+
    (if (uuid? id)
      (anomaly/let-ok [resolved (durability/resolve-qualified-root root)]
        (let [read! (partial read-committed! resolved id)
              result (lock/with-run-lock resolved id (partial inspect-locked! root resolved read!))]
          (when (lock/interrupted-result? result) (.interrupt (Thread/currentThread)))
          result))
      (files/refused :invalid-input))
    (catch InterruptedException _
      (.interrupt (Thread/currentThread))
      (files/refused :unavailable))
    (catch map? _ (files/refused :unavailable))
    (catch Exception _ (files/refused :unavailable))))

(comment (current-published-reference! nil nil))
