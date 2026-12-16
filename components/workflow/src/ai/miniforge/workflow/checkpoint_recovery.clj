;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.workflow.checkpoint-recovery
  "Pin the current committed checkpoint without restoring any execution state."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.workflow.boundary.checkpoint-directory :as directory]
            [ai.miniforge.workflow.boundary.checkpoint-recovery-files :as files]
            [ai.miniforge.workflow.checkpoint-store-lock :as lock]
            [ai.miniforge.workflow.checkpoint-store-paths :as paths]
            [ai.miniforge.workflow.schemas :as schemas]
            [babashka.fs :as fs]
            [malli.core :as m])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} complete-manifest? [id manifest]
  (let [completed (:workflow/phases-completed manifest)
        declared (:workflow/phase-checkpoints manifest)]
    (and (m/validate schemas/CheckpointManifest manifest)
         (= id (:workflow/id manifest))
         (= (count completed) (count declared) (count (set completed)))
         (= (set completed) (set (keys declared))))))

(defn- ^{:stratum 0} load-phases! [run-dir expected manifest]
  (reduce-kv (fn [loaded phase recorded]
               (let [record (when (files/generation-id run-dir recorded phase) (files/read! recorded))]
                 (if (and (= phase (:workflow/phase record))
                          (map? (:phase/result record))
                          (= expected (select-keys record (keys expected))))
                   (assoc loaded phase record)
                   (reduced (files/refused :conflict)))))
             {}
             (:workflow/phase-checkpoints manifest)))

(defn- ^{:stratum 0} load-snapshot! [run-dir {:keys [workflow/machine-snapshot-path]}]
  (if-let [id (files/generation-id run-dir machine-snapshot-path nil)]
    (anomaly/let-ok [snapshot (files/read! machine-snapshot-path)]
      [id snapshot])
    (files/refused :conflict)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} read-committed! [root id]
  (let [run-dir (directory/exact-existing! (paths/workflow-checkpoint-dir root id))]
    (anomaly/let-ok [manifest (files/read! (fs/path run-dir paths/manifest-filename))
                    _manifest (if (complete-manifest? id manifest)
                                manifest (files/refused :conflict))
                    [generation snapshot] (load-snapshot! run-dir manifest)
                    expected (select-keys manifest [:workflow/id :workflow/workflow-id :workflow/workflow-version])
                    phases (load-phases! run-dir expected manifest)]
      (if (and (m/validate schemas/MachineSnapshot snapshot)
               (= [id (:workflow/workflow-id manifest) (:workflow/workflow-version manifest)]
                  ((juxt :execution/id :execution/workflow-id :execution/workflow-version) snapshot)))
        (anomaly/let-ok [digest (artifact/content-digest [manifest snapshot phases])]
          {:workflow/id id :checkpoint/generation generation
           :checkpoint/content-hash digest
           :checkpoint/recorded-at (Instant/parse (:workflow/last-checkpoint-at manifest))})
        (files/refused :conflict)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} current-published-reference! [root id]
  (try
    (if (uuid? id)
      (anomaly/let-ok [resolved (durability/resolve-qualified-root root)]
        (let [result (lock/with-run-lock resolved id #(read-committed! resolved id))]
          (when (lock/interrupted-result? result) (.interrupt (Thread/currentThread)))
          result))
      (files/refused :invalid-input))
    (catch InterruptedException interrupted
      (.interrupt (Thread/currentThread))
      (throw interrupted))
    (catch Exception _ (files/refused :unavailable))))

(comment (current-published-reference! nil nil))
