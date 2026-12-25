;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.environment-notifications
  "Project one persistence record, or a governed capsule's open egress,
   onto existing log and event surfaces."
  (:require [ai.miniforge.logging.interface :as log]
            [ai.miniforge.workflow.messages :as messages]
            [ai.miniforge.workflow.boundary.environment :as boundary]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private persist-tier-by-mode {:governed :remote :local :worktree})

(defn- ^{:stratum 0} log-persisted! [logger data]
  (let [reference (or (:bundle-path data) (:commit-sha data))
        message (messages/system :env/persisted {:reference reference})]
    (log/info logger :workflow :workflow/workspace-persisted {:message message :data data})))

(defn ^{:stratum 0} warn-open-egress!
  "Warn that governed capsule `env` has open egress (N11-delta-2 EG.41): a
   warning naming it on `logger`, and a :capsule/open-egress event for run
   `run-id` on `stream` when there is one. Nothing for a capsule whose
   executor reports closed egress, or reports none."
  [logger stream run-id env]
  (when (get-in env [:environment-metadata :egress/open?])
    (let [capsule (:environment-id env)]
      (log/warn logger :workflow :workflow/capsule-open-egress
                {:message (messages/t :env/open-egress {:capsule capsule})
                 :data {:environment-id capsule}})
      (when stream
        (boundary/publish-open-egress! stream run-id capsule)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} event-data [context phase env-id data]
  (let [tier (get persist-tier-by-mode (:execution/mode context) :worktree)]
    {:phase phase
     :env-id env-id
     :branch (:branch data)
     :commit-sha (:commit-sha data)
     :bundle-path (:bundle-path data)
     :persist-tier tier}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} announce! [logger context phase env-id data]
  (let [record (event-data context phase env-id data)]
    (log-persisted! logger record)
    (when-let [stream (:event-stream context)]
      (boundary/publish-persisted! stream (:execution/id context) record))))

(comment ::workspace-persistence-notifications)
