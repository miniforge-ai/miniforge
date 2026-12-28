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
(ns ai.miniforge.agent.reviewer.scope
  "The reviewer's effective scope and the partition of LLM findings by it.

   The scope is the task's declared paths plus each path its artifact changes
   outside them: findings in scope drive the verdict, the rest are advisory.
   A task without a declared scope is a programmer error."
  (:require [ai.miniforge.agent.messages :as msg]
            [ai.miniforge.agent.reviewer.artifact :as artifact]
            [ai.miniforge.agent.scope-paths :as paths]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

;; Resolution
(defn- ^{:stratum 0} clean-scope-paths
  "Drop blank and non-string entries, trim whitespace, dedupe."
  [paths]
  (->> paths
       (keep #(when (string? %) (not-empty (str/trim %))))
       distinct
       vec
       not-empty))

(defn- ^{:stratum 0} artifact-paths
  "The paths the artifact under review records the task changing, resolved
   the way the reviewer resolves the artifact its gates check."
  [input]
  (let [[reviewed _] (artifact/extract-artifact-and-id input)]
    (concat (keep :path (:code/files reviewed))
            (:code/file-paths reviewed))))

;; Per-file matching
(defn ^{:stratum 0} in-scope-issue?
  "True when a `ReviewIssue`'s `:file` falls inside `scope`.

   - `:file` blank → true (file-level concern with no path attribution;
     conservatively kept so the LLM can still surface a real concern
     when it didn't name a file).
   - Otherwise → the shared path matcher accepts an exact file or directory child."
  [scope issue]
  (let [file (some-> (:file issue) str str/trim not-empty)]
    (if (nil? file)
      true
      (paths/in-scope? scope file))))

;; Telemetry
(defn ^{:stratum 0} filter-applied-event
  "Build the canonical `:reviewer.scope/filter-applied` log payload for a
   single filter pass. Extracted so the initial-parse and enumeration-
   retry sites in the reviewer share one shape (rule 006-style factory
   for a repeated map)."
  [{:keys [scope filtered-count kept-count retry-path]}]
  {:data {:scope          scope
          :filtered-count filtered-count
          :kept-count     kept-count
          :retry-path     retry-path
          :message        (msg/t :reviewer.scope/filter-applied
                                 {:filtered-count filtered-count
                                  :kept-count     kept-count})}})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} declared-scope
  "The most specific scope a task declares: `:task/scope` (dispatch layer),
   then `:task/files-in-scope` (a DAG task's planned files), then the
   intent's `:scope` (the spec). Levels are not merged, because the spec's
   broader scope would dilute a task's. Nil when no level has a usable path,
   which is the case `effective-review-scope` refuses."
  [input]
  (let [intent (:task/intent input)]
    (or (clean-scope-paths (:task/scope input))
        (clean-scope-paths (:task/files-in-scope input))
        (when (map? intent) (clean-scope-paths (:scope intent))))))

(defn- ^{:stratum 1} changed-outside [scope input]
  (remove (partial paths/in-scope? scope)
          (clean-scope-paths (artifact-paths input))))

(defn ^{:stratum 1} partition-issues-by-scope
  "Split `issues` against `scope` and return
   `{:in-scope [...] :out-of-scope [...]}`."
  [scope issues]
  (let [{in true out false} (group-by #(in-scope-issue? scope %) issues)]
    {:in-scope     (vec in)
     :out-of-scope (vec out)}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} effective-review-scope
  "The paths a review judges: the declared scope, then each path the
   artifact changes outside it. A file the task wrote is judged whether or
   not the plan named it; a file it left alone outside the declared scope
   is not. Returns a deduped vector of non-blank strings.

   Raises `IllegalArgumentException` when no level declares a scope:
   reviewing every file without one reintroduces the scope creep the
   declared scope exists to stop."
  [input]
  (let [declared (or (declared-scope input)
                     (throw (IllegalArgumentException. (msg/t :reviewer.scope/missing))))]
    (into declared (changed-outside declared input))))
