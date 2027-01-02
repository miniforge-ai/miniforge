;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.tui-views.update.workflow-context
  "Detail defaults, workflow snapshots and the subviews that display them."
  (:require [ai.miniforge.tui-views.model :as model]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} workflow-subviews
  "Sub-views for a workflow item, cycled with Tab."
  [:workflow-detail :evidence :artifact-browser])

(defn- ^{:stratum 0} phase-status [status]
  (case status
    :failed :failed
    (:success :completed) :success
    :running))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} in-detail-subview? [model]
  (and (some? (get-in model [:detail :workflow-id]))
       (boolean (some #{(:view model)} workflow-subviews))))

(defn- ^{:stratum 1} row-detail [{:keys [phase status agents gate-results duration-ms error]}]
  (assoc (:detail (model/init-model))
         :current-phase phase
         :phases (if phase [{:phase phase :status (phase-status status)}] [])
         :current-agent (when-let [[agent entry] (first agents)]
                          (assoc entry :agent agent))
         :evidence (when (seq gate-results)
                     {:validation {:results gate-results}})
         :duration-ms duration-ms
         :error error))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} workflow-detail-context
  "Prefer the snapshot, but never let it substitute a different workflow."
  [wf]
  (merge (row-detail wf) (:detail-snapshot wf) {:workflow-id (:id wf)}))

(comment (workflow-detail-context {:id :example}))
