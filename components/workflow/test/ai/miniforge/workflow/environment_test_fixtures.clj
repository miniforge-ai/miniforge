;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.environment-test-fixtures
  (:require [ai.miniforge.dag-executor.interface :as dag]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} task-executor
  "A TaskExecutor of `kind` for a run handed one before it starts. Each
   method returns a canned ok result and touches nothing: its persist finds
   nothing to commit, as for a clean worktree."
  [kind]
  (reify dag/TaskExecutor
    (executor-type [_] kind)
    (available? [_] (dag/ok {:available? true}))
    (acquire-environment! [_ task-id _] (dag/ok {:environment-id (str task-id) :type kind :workdir "" :metadata {}}))
    (execute! [_ _ _ _] (dag/ok {:exit-code 0 :stdout "" :stderr ""}))
    (exec-argv [_ _ command _] (dag/ok {:argv (vec command)}))
    (copy-to! [_ _ _ _] (dag/ok {:copied-bytes 0}))
    (copy-from! [_ _ _ _] (dag/ok {:copied-bytes 0}))
    (release-environment! [_ _] (dag/ok {:released? true}))
    (environment-status [_ _] (dag/ok {:status :running}))
    (persist-workspace! [_ _ {:keys [branch]}]
      (dag/ok {:persisted? false :no-changes? true :commit-sha nil :branch branch}))
    (restore-workspace! [_ _ _] (dag/ok {:restored? false :commit-sha nil}))
    (write-session-files! [_ _ _ _] (dag/ok {:dir ""}))
    (remove-session-files! [_ _ _] (dag/ok {:removed? true}))))

(defn- ^{:stratum 0} acquire [workdir metadata _executor task-id _config]
  (dag/ok {:environment-id (str task-id) :workdir workdir :metadata metadata}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} executor-functions [workdir metadata]
  {:acquire-env! (partial acquire workdir metadata)
   :result-ok? dag/ok?
   :result-unwrap dag/unwrap})

(comment ::environment-port-fixtures)
