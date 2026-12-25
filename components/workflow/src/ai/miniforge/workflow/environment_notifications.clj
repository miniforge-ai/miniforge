;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.environment-notifications
  "Project one persistence record, a governed capsule's open egress, or a
   worktree not made at its base, onto existing log and event surfaces."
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
  "Warn about governed capsule `env`'s egress (N11-delta-2 EG.41): a
   warning naming it on `logger`, and a :capsule/open-egress event for run
   `run-id` on `stream` when there is one. When its metadata's
   :egress/open? is true, the warning says its egress is open; otherwise,
   as for a capsule its executor or its caller does not report on, that
   its egress could not be confirmed as restricted. Nothing only when it is
   false, or for no environment."
  [logger stream run-id env]
  (when-let [status (when env
                      (case (get-in env [:environment-metadata :egress/open?])
                        false nil
                        true  :open
                        :unconfirmed))]
    (let [capsule      (:environment-id env)
          unconfirmed? (= :unconfirmed status)]
      (log/warn logger :workflow (if unconfirmed? :workflow/capsule-egress-unconfirmed :workflow/capsule-open-egress)
                {:message (messages/t (if unconfirmed? :env/egress-unconfirmed :env/open-egress) {:capsule capsule})
                 :data {:environment-id capsule}})
      (when stream
        (boundary/publish-open-egress! stream run-id capsule status)))))

(defn ^{:stratum 0} warn-workspace-fallback!
  "Warn that `env`'s worktree was not made at its base: a warning naming
   it on `logger`, and a :workspace/fallback event for run `run-id` on
   `stream` when there is one. The worktree executor records a fallback
   as :fallback in the worktree's metadata; a governed capsule's record
   carries its host worktree's as :worktree-fallback. Nothing when
   neither is there."
  [logger stream run-id env]
  (let [[worktree fallback] (if-let [capsule-host (:worktree-fallback env)]
                              [(:worktree-environment-id env) capsule-host]
                              [(:environment-id env) (get-in env [:environment-metadata :fallback])])]
    (when fallback
      (log/warn logger :workflow :workflow/workspace-fallback
                {:message (messages/t :env/workspace-fallback {:environment worktree
                                                               :base-ref    (:base-ref fallback)
                                                               :reason      (:reason fallback)})
                 :data {:environment-id worktree :fallback fallback}})
      (when stream
        (boundary/publish-workspace-fallback! stream run-id worktree fallback)))))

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
