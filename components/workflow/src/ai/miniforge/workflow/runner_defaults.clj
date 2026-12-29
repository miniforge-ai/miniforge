;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.workflow.runner-defaults
  "Configuration-as-data for the workflow runner. The active values live
   in config/workflow/runner/defaults.edn under :runner/defaults, read
   and checked once (`runner-defaults-resource/read-defaults`); each
   getter's fallback applies only to a key the resource leaves out."
  (:require [ai.miniforge.workflow.runner-defaults-resource :as resource]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} default-governed-time-limit-seconds
  "Fallback wall-clock limit of a governed run, 6 hours, for a
   defaults.edn without :governed-time-limit-seconds. The active value
   comes from defaults.edn."
  21600)

(def ^{:stratum 0} ^:private defaults
  "Loaded once, by `resource/read-defaults`."
  (delay (resource/read-defaults)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} max-phases           [] (get @defaults :max-phases 50))

(defn ^{:stratum 1} max-redirects        [] (get @defaults :max-redirects 5))

;; Infra-retry budget (Fable §2.4): transient infrastructure verdicts
;; (timeout/rate-limit/backend-died) retry the SAME phase up to this many
;; times — a budget DISTINCT from max-redirects, so a flaky provider can't
;; burn the work/redirect budget. EDN value is 1 (one retry per phase-LLM
;; call). Fallback of 3 is a safety net when the EDN resource is absent.
(defn ^{:stratum 1} max-infra-retries    [] (get @defaults :max-infra-retries 3))

(defn ^{:stratum 1} max-consecutive-phase-retries
  "Cap on how many times the SAME phase may run in immediately consecutive
   pipeline iterations before the workflow fails loud. Distinct from
   `max-phases` (total steps) and `max-redirects` (phase→phase redirects):
   this catches a single phase retrying itself in place (e.g. implement
   failing + re-entering on every agent stall), which would otherwise burn
   up to `max-phases` iterations — hours of tokens — before stopping."
  [] (get @defaults :max-consecutive-phase-retries 3))

(defn ^{:stratum 1} max-backoff-ms       [] (get @defaults :max-backoff-ms 30000))

(defn ^{:stratum 1} merge-cleanup-grace-ms
  "How long a DAG merge's worktree cleanup may run its git steps past the
   run's deadline (`dag-merge-git/cleanup-deadline-ms`), so a merge
   stopped at the deadline still removes its worktree's registration."
  [] (get @defaults :merge-cleanup-grace-ms 10000))

(defn ^{:stratum 1} merge-git-stop-grace-ms
  "How long a DAG merge's git step gets between SIGTERM and SIGKILL, and
   for each later wait of its stop (`dag-merge-git/run-git-by`). All of
   them are taken from the time left before the run's deadline, each at
   most a quarter of it."
  [] (get @defaults :merge-git-stop-grace-ms 2000))

(defn ^{:stratum 1} backoff-base-ms      [] (get @defaults :backoff-base-ms 1000))

(defn ^{:stratum 1} pause-poll-interval-ms [] (get @defaults :pause-poll-interval-ms 1000))

(defn ^{:stratum 1} governed-time-limit-seconds
  "Wall-clock limit of a governed run given no `mf run --max-time`,
   whose workflow sets no [:workflow/config :max-total-time-seconds],
   and that no deadline of a run that started it bounds
   (`runner-time-limit`):
   defaults.edn's :governed-time-limit-seconds, 6 hours, else
   `default-governed-time-limit-seconds`."
  [] (get @defaults :governed-time-limit-seconds default-governed-time-limit-seconds))

(defn ^{:stratum 1} default-workdir      [] (get @defaults :default-workdir "/workspace"))

(defn ^{:stratum 1} task-branch-prefix   [] (get @defaults :task-branch-prefix "task/"))

(defn ^{:stratum 1} default-docker-image [] (get @defaults :default-docker-image "docker.io/miniforge/task-runner-clojure:latest"))
