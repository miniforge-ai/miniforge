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
(ns ai.miniforge.agent.curator
  "Curator schemas, evidence collection, and extensible implementation or merge-resolution checks."
  (:require [ai.miniforge.agent.curator.evidence :as evidence]
            [ai.miniforge.agent.curator.pipeline :as pipeline]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} FileEntry evidence/FileEntry)

(def ^{:stratum 0} curator-system-prompt evidence/curator-system-prompt)

(def ^{:stratum 0} non-substantive-paths evidence/non-substantive-paths)

(def ^{:stratum 0} CuratedArtifact evidence/CuratedArtifact)

(def ^{:stratum 0} substantive-file? evidence/substantive-file?)

(def ^{:stratum 0} validate-curated-artifact evidence/validate-curated-artifact)

(def ^{:stratum 0} collect-files+diagnostic pipeline/collect-files+diagnostic)

(def ^{:stratum 0} collect-files pipeline/collect-files)

(def ^{:stratum 0} curate pipeline/curate)

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} curate-implement-output
  "Take an implementer's result + environment state → structured code artifact.

   Fast-fails when no files were written (replacing the silent-retry failure
   mode where the implementer exhausts turns without producing output).

   This is a thin wrapper around `(curate (assoc input :curator/kind :implement))`.
   Existing callers (e.g. `phase-software-factory.implement`) keep working
   unchanged; new callers should prefer `curate` directly so the dispatch
   key is explicit.

   Input keys:
     :implementer-result    (required)  the map returned by the implementer agent
     :worktree-path         (required)  path to the environment's working dir
     :pre-session-snapshot              enables accurate diff (recommended)
     :env-id, :executor, :execute-fn    required for capsule-mode diff
     :intent-scope                      vec of paths declared in :spec/intent :scope
     :spec-description                  for LLM context
     :llm-client                        optional pre-resolved LLM client
     :logger                            optional

   Output:
     response/success with :output being a CuratedArtifact, or
     response/error when the implementer wrote no files."
  [input]
  (curate (assoc input :curator/kind :implement)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Deterministic-only curate (no LLM)
  (curate-implement-output
   {:implementer-result
    {:output
     {:code/files [{:path "src/foo/bar.clj"
                    :content "(ns foo.bar)"
                    :action :create}
                   {:path "test/foo/bar_test.clj"
                    :content "(ns foo.bar-test)"
                    :action :create}]}}
    :worktree-path "/tmp/wt"
    :intent-scope ["src/foo/bar.clj" "test/foo/bar_test.clj"]
    :spec-description "Add a bar function."})

  ;; Empty-diff fast fail
  (curate-implement-output
   {:implementer-result {:output {:code/files []}}
    :worktree-path "/tmp/wt"})

  :leave-this-here)
