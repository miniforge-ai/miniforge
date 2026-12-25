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
(ns ai.miniforge.pr-lifecycle.conflict-resolution
  "Spec §6.4 hook: when a PR turns CONFLICTING with its base branch, run the
   merge-resolution sub-workflow on it and push the resolution commit to the
   PR branch. The resolver is injected: calling workflow.merge-resolution
   directly would make a workflow → pr-lifecycle → workflow dependency cycle.
   Reading the conflict lives in `conflict-resolution.git`, pushing the
   resolution in `conflict-resolution.push`."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.pr-lifecycle.conflict-resolution.git :as git]
   [ai.miniforge.pr-lifecycle.conflict-resolution.push :as push]
   [ai.miniforge.pr-lifecycle.messages :as messages]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

;; State classification
(def ^{:stratum 0} conflict-marker-re
  "Heuristic match for GitHub `mergeable` and `mergeStateStatus`
   fields when the PR is CONFLICTING with its base. We match both
   the lowercase `mergeable: \"CONFLICTING\"` and the
   `mergeStateStatus: \"DIRTY\"` shapes — GitHub reports DIRTY when
   the merge would conflict. CLEAN / HAS_HOOKS are treated as
   non-conflicting; everything we can't confidently classify falls
   into :unknown so the caller chooses what to do (the safe default
   is don't auto-resolve)."
  #"(?i)CONFLICTING|\"mergeStateStatus\"\s*:\s*\"DIRTY\"")

;; conflict-input shape
(defn ^{:stratum 0} build-pr-conflict-input
  "Assemble the conflict-input map that workflow.merge-resolution/
   resolve-conflict! expects, with the two-parent shape from spec
   §6.4: PR branch + PR base. Order is fixed (PR branch first, base
   second) so replays produce the same input-key.

   Inputs:
   - `pr` — `{:pr/id :pr/branch :pr/base :pr/head-sha :pr/base-sha}`.
   - `conflict-paths` — vector of relative paths from the worktree.

   The :merge/conflicts entries carry a `:stages` placeholder
   (`[\"1\" \"2\" \"3\"]` — pre-merge / ours / theirs) consistent
   with how the dag-orchestrator emits them; build-resolution-prompt
   joins them with '/' for display so the agent sees a stable
   shape."
  [{:pr/keys [id branch base head-sha base-sha]} conflict-paths]
  {:task/id          (str "pr-" id)
   :merge/parents    [{:task/id    :pr-branch
                       :branch     branch
                       :commit-sha head-sha
                       :order      0}
                      {:task/id    :pr-base
                       :branch     base
                       :commit-sha base-sha
                       :order      1}]
   :merge/strategy   :git-merge
   :merge/input-key  (str "pr-" id "-" head-sha "-" base-sha)
   :merge/conflicts  (mapv (fn [p] {:path p :stages ["1" "2" "3"]})
                           conflict-paths)})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} classify-merge-state
  "Parse GitHub's mergeable / mergeStateStatus JSON output into a
   simple keyword. Inputs come from `gh pr view --json
   mergeable,mergeStateStatus`. Returns one of:
   - :mergeable     — clean, OK to merge
   - :conflicting   — CONFLICTING with base; resolution can engage
   - :unknown       — GitHub hasn't computed yet, or anything else

   Conservative on classification: only emit :conflicting when we
   see a clear conflict signal. UNKNOWN/PENDING stay :unknown so
   the caller polls again rather than running the resolution
   sub-workflow on a state GitHub itself isn't sure about."
  [gh-output]
  (cond
    (or (nil? gh-output) (str/blank? gh-output)) :unknown
    (re-find conflict-marker-re gh-output) :conflicting
    (re-find #"(?i)\"mergeable\"\s*:\s*\"MERGEABLE\"" gh-output) :mergeable
    :else :unknown))

;; Public entry — orchestrate the §6.4 hook (Stage 3c)
(defn ^{:stratum 1} resolve-pr-conflicts!
  "Spec §6.4 entry point. Run the merge-resolution sub-workflow on
   a PR that's CONFLICTING with its base, then push the resolution
   commit to the PR branch.

   Inputs (one map for clarity at the call site):
   - `:worktree-path` — local worktree where the PR branch is
     checked out and the attempted merge with base has produced
     conflict markers. Caller is responsible for staging that
     state — keeping it outside this fn lets it be exercised
     independently in tests. The merge must be of `:pr/base-sha` into
     `:pr/head-sha`: a resolution with other parents is not pushed.
   - `:pr` — `{:pr/id :pr/branch :pr/base :pr/head-sha :pr/base-sha}`.
   - `:resolve-fn` — injected
     `(fn [{:keys [conflict-input host-repo worktree-path task-id]}])`.
     Compatible with workflow.merge-resolution/resolve-conflict!.
     Caller supplies it to avoid the workflow → pr-lifecycle dep
     cycle.
   - `:context` — optional, carries `:logger`. Forwarded to
     resolve-fn via its own opts where useful.

   Returns:
   - dag/ok `{:resolved? true :pushed-sha <sha> :iterations N}` on
     success.
   - The terminal `:dag-multi-parent-unresolvable` anomaly from
     the resolver on resolution failure (caller surfaces to the
     human review path).
   - dag/err when extract-conflict-paths fails, or push-resolution!
     refuses the resolution or cannot push it."
  [{:keys [worktree-path pr resolve-fn context]}]
  (let [logger (:logger context)
        paths-r (git/extract-conflict-paths worktree-path)]
    (when logger
      (log/info logger :pr-lifecycle :conflict-resolution/starting
                {:message (messages/t :conflict-resolution/starting)
                 :data    {:pr/id (:pr/id pr)
                           :pr/branch (:pr/branch pr)}}))
    (cond
      (dag/err? paths-r)
      paths-r

      (empty? (:data paths-r))
      (dag/err :no-conflicts-detected
               (messages/t :conflict-resolution/no-conflicts)
               {:pr/id (:pr/id pr)})

      :else
      (let [conflict-input (build-pr-conflict-input pr (:data paths-r))
            ;; Key is :task-id (unnamespaced) to match the
            ;; workflow.merge-resolution/resolve-conflict! contract,
            ;; which destructures `[{:keys [... task-id ...]}]`. The
            ;; conflict-input itself stores the namespaced :task/id
            ;; (matching the conflict-anomaly shape from the
            ;; orchestrator) — the unwrap-then-rewrap is intentional.
            ;;
            ;; :host-repo and :worktree-path are the same path here.
            ;; For PR-lifecycle the agent edits the cloned repo
            ;; directly (no separate bare/worktree split), so the
            ;; resolver's host-repo concept collapses to the
            ;; worktree. Slice 3d may revisit if the lifecycle moves
            ;; to a worktree-off-bare layout.
            outcome (resolve-fn {:conflict-input conflict-input
                                 :host-repo      worktree-path
                                 :worktree-path  worktree-path
                                 :task-id        (:task/id conflict-input)})]
        (if (dag/ok? outcome)
          (let [push-r (push/push-resolution! worktree-path pr (:commit-sha (:data outcome)) logger)]
            (if (dag/ok? push-r)
              (dag/ok (merge (:data push-r)
                             {:resolved?  true
                              :iterations (:iterations (:data outcome))}))
              push-r))
          ;; outcome is the terminal :dag-multi-parent-unresolvable
          ;; anomaly — pass it through unchanged so the caller can
          ;; surface to the human review path.
          outcome)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Classify a gh pr view output
  (classify-merge-state "{\"mergeable\":\"CONFLICTING\",\"mergeStateStatus\":\"DIRTY\"}")
  ;; => :conflicting

  ;; Build the conflict-input shape
  (build-pr-conflict-input
   {:pr/id 123 :pr/branch "feat/x" :pr/base "main"
    :pr/head-sha "abc1234" :pr/base-sha "def5678"}
   ["src/conflict.txt"])

  :leave-this-here)
