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
(ns ai.miniforge.workflow.observe-phase.worklist
  "Worklist entries and persistence for the Observe phase."
  (:require [ai.miniforge.clock.interface :as clock]
            [ai.miniforge.config.interface :as config]
            [ai.miniforge.logging.interface :as log]
            [ai.miniforge.pr-lifecycle.interface :as pr-lifecycle]
            [ai.miniforge.schema.interface :as schema]
            [babashka.process :as process]
            [clojure.string :as str]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

;; Pure worklist helpers
(def ^{:stratum 0} ^:private ms-per-second
  "Milliseconds per second. Converts poll-interval-ms to the integer-seconds
   value the worklist entry stores under :pr/poll-interval."
  1000)

(defn- ^{:stratum 0} pr-url->repo
  "Extract `owner/repo` from a GitHub-style PR URL, or nil."
  [pr-url]
  (when (string? pr-url)
    (let [parts (str/split pr-url #"/")]
      (when-let [pull-idx (some #(when (= "pull" (nth parts % nil)) %)
                                (range (count parts)))]
        (when (>= pull-idx 2)
          (str (nth parts (- pull-idx 2))
               "/"
               (nth parts (dec pull-idx))))))))

(defn- ^{:stratum 0} remote-origin-url
  "Shell `git config --get remote.origin.url` in worktree-path.
   Returns the trimmed URL string, or nil on blank/nil path or process failure."
  [worktree-path]
  (when-not (str/blank? worktree-path)
    (try+
      (let [proc @(process/process ["git" "config" "--get" "remote.origin.url"]
                                   {:dir worktree-path :out :string :err :string :throw false})]
        (when (zero? (:exit proc))
          (str/trim (:out proc))))
      (catch Object _ nil))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} pr-info->worklist-entry
  "Map a pr-info map to a WorklistPrEntry. Returns nil when required
   fields (url, number, repo) cannot be resolved. Accepts both the
   `:pr/url`/`:pr/number` (DAG) and `:pr-url`/`:pr-number` (release)
   key shapes. poll-interval-ms and abandon-after-hours travel from the
   resolved monitor-config — no operational literal is introduced here.

   `now` is a java.util.Date stamped by the caller; never calls the
   clock internally so tests can pin the timestamp to a fixed value."
  [pr-info poll-interval-ms abandon-after-hours now]
  (let [url    (or (:pr/url pr-info) (:pr-url pr-info))
        number (some-> (or (:pr/number pr-info) (:pr-number pr-info) (:pr/id pr-info)) int)
        repo   (or (:pr/repo pr-info) (pr-url->repo url))]
    (when (and url number repo)
      (cond-> {:pr/url      url
               :pr/number   number
               :pr/repo     repo
               :pr/added-at now}
        poll-interval-ms
        (assoc :pr/poll-interval (int (/ poll-interval-ms ms-per-second)))
        abandon-after-hours
        (assoc :pr/abandon-after-hours (int abandon-after-hours))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} try-persist-worklist!
  "Best-effort: persist the PR monitor worklist before detaching the
   monitor future. Derives the repo key from the git remote origin URL,
   resolves the worklist path under `config/miniforge-home`, and writes
   the entry. Logs a warning on failure but never throws — the in-process
   monitor continues regardless. All operational values (poll-interval,
   abandon-after-hours) come from the already-resolved monitor-config.

   Timestamps are obtained from `clock/now-ms` so tests can pin them
   via `with-redefs`. The self-author is not persisted — resume re-derives
   it from the git login (`current-github-login`), matching how
   resolve-monitor-config resolves it here."
  [monitor-config pr-infos logger]
  (let [worktree-path  (:worktree-path monitor-config)
        poll-ms        (:poll-interval-ms monitor-config)
        abandon-hours  (:abandon-after-hours monitor-config)
        now            (java.util.Date. (clock/now-ms))
        remote-url     (remote-origin-url worktree-path)]
    (when remote-url
      (try+
        (let [rkey    (pr-lifecycle/worklist-repo-key remote-url)
              path    (pr-lifecycle/worklist-path (config/miniforge-home) rkey)
              entries (keep #(pr-info->worklist-entry % poll-ms abandon-hours now) pr-infos)
              entry   {:worklist/repo-key   rkey
                       :worklist/prs        (vec entries)
                       :worklist/updated-at now}
              result  (pr-lifecycle/persist-worklist! path entry)]
          (when (and logger (schema/failed? result))
            (log/warn logger :observe :observe/worklist-persist-failed
                      {:data {:path path :remote-url remote-url :result result}})))
        (catch Object e
          (when logger
            (log/warn logger :observe :observe/worklist-persist-failed
                      {:data {:error (str e)
                              :worktree-path worktree-path
                              :remote-url remote-url}})))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Worklist helper examples
  (pr-url->repo "https://github.com/org/repo/pull/42")
  ;; => "org/repo"

  (pr-info->worklist-entry {:pr-url "https://github.com/org/repo/pull/42"
                            :pr-number 42}
                           60000
                           72
                           (java.util.Date.))
  ;; => {:pr/url "..." :pr/number 42 :pr/repo "org/repo"
  ;;     :pr/added-at #inst "..." :pr/poll-interval 60
  ;;     :pr/abandon-after-hours 72}

  :leave-this-here)
