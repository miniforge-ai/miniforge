;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.runner-failure-event
  "Project authoritative execution or phase failures into terminal event facts."
  (:require [ai.miniforge.failure-classifier.interface :as failure]
            [ai.miniforge.workflow.messages :as messages]
            [ai.miniforge.workflow.runner-failure-source :as source]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} specific-message
  "The message the failure's error or cause carries, or nil when neither
   carries one."
  [error cause]
  (or (when (string? error) error)
      (:message error) (:anomaly/message cause)))

(defn- ^{:stratum 0} classified [error cause message]
  (failure/event-options
   (assoc (select-keys cause [:anomaly/type :anomaly/subtype :anomaly/category])
          :exception/class (or (get-in cause [:anomaly/data :anomaly/ex-class])
                               (:anomaly/ex-class cause)
                               (get-in cause [:anomaly/data :exception/class])
                               (get-in error [:data :exception/class]))
          :error/message message)))

(defn- ^{:stratum 0} selected-failure [context]
  (let [execution-error (source/execution-error context)
        phase-name (or (:phase execution-error) (:execution/current-phase context)
                       (:execution/attempt-phase context)
                       (get-in context [:phase :name]))
        phase (get-in context [:execution/phase-results phase-name] (:phase context))]
    (assoc (source/select-failure context phase-name execution-error phase)
           :phase-name phase-name)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} reason
  "The message of the failure that ended CONTEXT's run, the one `data`
   reports, or nil when no error or cause carries one, so a caller can
   supply its own default."
  [context]
  (let [{:keys [error cause]} (selected-failure context)]
    (specific-message error cause)))

(defn ^{:stratum 1} data [context]
  (let [errors (:execution/errors context)
        {:keys [phase-name error cause]} (selected-failure context)
        message (or (specific-message error cause) (messages/t :status/failed))
        details (cond-> {:message message :errors errors}
                  error (assoc :diagnostic error)
                  cause (assoc :anomaly cause))
        options (cond-> (classified error cause message)
                  (keyword? phase-name) (assoc :workflow/failure-phase phase-name))]
    {:error details :options options}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} failure-options
  "Only the selected attempt can attribute a terminal failure."
  [context]
  (select-keys (:options (data context)) [:failure/class :failure/attribution]))

(defn ^{:stratum 2} failure-class
  "The canonical failure class (N1 §5.3.3) of the failure that ended
   CONTEXT's run: the `:failure/class` that `data` gives the run's
   :workflow/failed event."
  [context]
  (get-in (data context) [:options :failure/class]))

(comment
  (data {}))
