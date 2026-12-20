;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.host-restore
  "Keep controller-owned history out of legacy host execution."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.workflow.messages :as messages]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} controller-record? [record]
  (and (map? record)
       (or (:resume/requires-controller? record)
           (some #(contains? record %) [:workflow/identity-digest :workflow/attempt-id
                                        :authority/fence-generation :record/binding
                                        :checkpoint/generation :checkpoint/digests])
           (not= 1 (get record :checkpoint/format-version 1)))))

(defn- ^{:stratum 0} consistent? [mode record]
  (or (nil? record)
      (and (map? record)
           (= mode (get record :execution-mode mode) (get record :execution/mode mode)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} refusal
  "Check before claiming a run, even if phase results are absent. Pure context
   construction can preserve an explicit governed mode with a supplied capsule.
   Only a positively recorded local snapshot can resume through the host runner."
  [workflow input opts operation]
  (let [snapshot (:resume-machine-snapshot opts)
        recorded (:execution/mode snapshot)
        saved (:execution/opts snapshot)
        requested (get opts :execution-mode :local)]
    (when (or (some controller-record? [workflow input opts snapshot saved
                                        (:execution/input snapshot) (:manifest opts)])
              (and (some? snapshot)
                   (not (and (or (= :local recorded)
                                 (and (= :context operation) (= :governed recorded)))
                             (= requested recorded)
                             (every? (partial consistent? recorded) [opts snapshot saved])))))
      (anomaly/anomaly :unauthorized (messages/t :resume/controller-required) {}))))

(comment ::host-restore)
