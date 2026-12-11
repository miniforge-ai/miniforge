;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.runner-start
  "Admit workflow execution through its lifecycle publication boundary."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.response.interface :as response]
            [ai.miniforge.supervisory-state.interface :as supervisory]
            [ai.miniforge.workflow.checkpoint-store :as checkpoints]
            [ai.miniforge.workflow.context :as context]
            [ai.miniforge.workflow.runner-checkpoint :as runner-checkpoint]
            [ai.miniforge.workflow.runner-events :as events]
            [ai.miniforge.workflow.runner-outcome :as outcome]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} refused [ctx event-type failure]
  (let [message (:message (response/anomaly->event-data failure))
        error (outcome/make-execution-error :workflow-start-publication-failed message
                                            {:event/type event-type :anomaly failure})]
    (-> ctx (update :execution/errors conj error) context/transition-to-failed)))

(defn- ^{:stratum 0} publish-start!
  "[event-type receipt]. A resume's start event is :workflow/resumed: it
   never re-emits :workflow/started (N3 §3.21)."
  [stream ctx resume-from]
  (if resume-from
    [:workflow/resumed (events/publish-workflow-resumed! stream ctx resume-from)]
    [:workflow/started (events/publish-workflow-started! stream ctx)]))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} admit! [stream ctx skip-lifecycle? resume-from]
  (when stream (supervisory/ensure-attached! stream))
  ;; The start checkpoint is written first and reported after the start
  ;; event: a failed write is warned about (never thrown), a written one
  ;; announced, so a run that dies in its first phase still names its
  ;; checkpoint root in its events. A refused start reports only a failed
  ;; write.
  (let [written (checkpoints/persist-execution-state! ctx)
        [event-type receipt] (when-not skip-lifecycle? (publish-start! stream ctx resume-from))]
    (if (anomaly/any-anomaly? receipt)
      (do (when (anomaly/anomaly? written) (runner-checkpoint/report! ctx written))
          (refused ctx event-type receipt))
      (do (runner-checkpoint/report! ctx written) ctx))))

(comment ::workflow-start-admission)
