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
(ns ai.miniforge.agent.curator.pipeline
  "Curator collection and dispatch over evidence primitives."
  (:require [ai.miniforge.response.interface :as response]
            [babashka.fs :as fs]
            [ai.miniforge.agent.artifact-session :as artifact-session]
            [ai.miniforge.agent.curator.evidence :as evidence]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} collect-files+diagnostic
  "Single-pass collection: resolve the substantive file diff AND a diagnostic
   in ONE traversal of the sources, in priority order:
   1. implementer-result :code/files (fast path)
   2. executor collection (capsule mode)
   3. local git-status collection (non-capsule only: a capsule's files are
      read only through its executor)

   Each source is probed at most once; later sources run only when earlier
   ones return nil (preserving the short-circuit — no executor IO / git scan
   when the result already carries files). Returns
   `{:files <substantive vector> :diagnostic <map>}`. The diagnostic reports
   raw vs substantive per-source counts plus the loss-mode signals
   (pre-session-snapshot?, worktree-path, collection-mode) so an empty result
   is debuggable without a second collection pass."
  [input]
  (let [capsule?    (evidence/capsule-collection? input)
        from-result (evidence/files-from-result (:implementer-result input))
        via-exec    (when (nil? from-result) (evidence/files-via-executor input))
        ;; Never for a capsule: its worktree path names its checkout in the
        ;; capsule, and git on the host would read what the host holds there.
        via-local   (when (and (nil? from-result) (nil? via-exec) (not capsule?))
                      (evidence/files-via-local-snapshot input))
        ;; nil when every source returned nil — filterv handles it, no (or … []).
        raw         (or from-result via-exec via-local)]
    {:files (filterv evidence/substantive-file? raw)
     :diagnostic {:source-file-counts {:from-result  (evidence/source-file-count from-result)
                                       :via-executor (evidence/source-file-count via-exec)
                                       :via-local    (evidence/source-file-count via-local)}
                  :pre-session-snapshot? (some? (:pre-session-snapshot input))
                  :worktree-path         (:worktree-path input)
                  :collection-mode       (if capsule? :capsule :local)
                  :env-id                (:env-id input)}}))

(defn- ^{:stratum 0} conflicted-paths-via-file-walk
  "Fallback when git grep can't run (non-git worktree, etc.). Streams
   each of `paths` (worktree-relative) looking for markers, or walks
   the whole worktree when `paths` is empty. Slower than git grep on
   large trees but correct."
  [worktree-path paths]
  (let [root (fs/canonicalize worktree-path)
        files (if (seq paths)
                (map #(fs/path root %) paths)
                (fs/glob root "**" {:hidden false}))]
    (->> files
         (filter evidence/file-has-conflict-markers?)
         (map (fn rel-path [p] (str (fs/relativize root p))))
         set)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} collect-files
  "Substantive file diff from available sources (priority order). Filters
   non-substantive files (session markers, miniforge runtime artifacts).
   Returns a vector (possibly empty). For the diagnostic alongside it, use
   `collect-files+diagnostic`."
  [input]
  (:files (collect-files+diagnostic input)))

(defn- ^{:stratum 1} scan-conflicted-paths
  "Return the set of relative paths in `worktree-path` whose contents
   contain a git conflict marker, checking only `paths` when it is
   non-empty. Returns nil when `worktree-path` is not an existing
   directory — the caller (`:merge-resolution` curator) treats nil as
   a fault and surfaces a typed error rather than silently reporting
   'no markers'."
  [worktree-path paths]
  (when (and (some? worktree-path) (fs/directory? worktree-path))
    (or (evidence/conflicted-paths-via-git-grep worktree-path paths)
        (conflicted-paths-via-file-walk worktree-path paths))))

;------------------------------------------------------------------------------ Layer 2

(defmulti ^{:stratum 2} curate
  "Dispatch implementation and merge-resolution checks on :curator/kind."
  (fn [input] (or (:curator/kind input) :implement)))

;; An implementer result that is a Cursor allowlist refusal is returned as
;; is, before any collection: Cursor never ran, so the working tree holds
;; no work of that turn.
(defmethod ^{:stratum 2} curate :implement
  [{:keys [intent-scope spec-description llm-client implementer-result] :as input}]
  (let [refused? (artifact-session/allowlist-refused? implementer-result)
        {:keys [files diagnostic]} (when-not refused? (collect-files+diagnostic input))]
    (cond
      refused? implementer-result
      (empty? files) (evidence/empty-diff-error input diagnostic)
      :else
      (let [tests-added? (evidence/detect-tests-added files)
            deviations (evidence/detect-scope-deviations files intent-scope)
            language (evidence/detect-language files)
            enrichment (evidence/enrich-via-llm llm-client files intent-scope spec-description)
            source (if enrichment :hybrid :deterministic)
            summary (or (not-empty (:llm/summary enrichment))
                        (evidence/deterministic-summary files))
            artifact (evidence/build-curated-artifact
                      {:files files
                       :summary summary
                       :tests-added? tests-added?
                       :deviations deviations
                       :language language
                       :enrichment enrichment
                       :source source})]
        (response/success
         artifact
         {:metrics (evidence/artifact-metrics files deviations tests-added? source)})))))

(defmethod ^{:stratum 2} curate :merge-resolution
  [{:keys [worktree-path scan-paths prior-conflicted-paths]}]
  (let [current-paths (scan-conflicted-paths worktree-path scan-paths)
        ;; Coerce prior-conflicted-paths to a set so callers can feed
        ;; the previous iteration's :conflicted-paths (a sorted vector
        ;; in our error data) back in directly without a type
        ;; mismatch hiding recurrence detection.
        prior-set (when (some? prior-conflicted-paths)
                    (set prior-conflicted-paths))]
    (cond
      ;; Worktree missing or not a directory — fault, not "markers
      ;; cleared". Surface explicitly so a misconfigured input doesn't
      ;; silently report success.
      (nil? current-paths)
      (evidence/worktree-missing-error worktree-path)

      ;; No markers remain — the agent did its job for this iteration.
      ;; The verify gate above will then check whether tests pass; the
      ;; curator's role is just the marker check.
      (empty? current-paths)
      (response/success
       {:resolution/markers-cleared? true}
       {:metrics {:conflicted-paths 0
                  :curator-source :deterministic}})

      ;; Markers still present AND the path set hasn't changed since
      ;; the prior iteration — agent is stuck. Terminate early.
      (and prior-set (= prior-set current-paths))
      (evidence/recurring-conflict-error worktree-path current-paths)

      ;; Markers still present but the path set has changed (some
      ;; resolved, others surfaced, or the conflict shape shifted).
      ;; The loop should re-prompt; this is a "keep going" terminal
      ;; for THIS iteration, not the whole loop.
      :else
      (evidence/markers-not-resolved-error worktree-path current-paths))))
