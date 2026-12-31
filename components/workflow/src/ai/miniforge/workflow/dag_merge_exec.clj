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
(ns ai.miniforge.workflow.dag-merge-exec
  "Runs one merge attempt for v2 multi-parent merge (miniforge#1317
   split of `dag-merge`): the `:git-merge` and `:sequential-merge`
   strategies (spec §4), and classifying a failed `git merge` exit
   code as a conflict (resolvable) vs. a fatal infrastructure error
   (not). No caching, no ref-writing, no resolution-sub-workflow
   dispatch — those are the caller's job."
  (:require
   [ai.miniforge.workflow.dag-merge-anomaly :as anomaly]
   [ai.miniforge.workflow.dag-merge-git :as merge-git]
   [ai.miniforge.response.interface :as response]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private strategy-failed-exit
  "`git merge`'s exit code when its strategy gives up and git restores
   the worktree, as octopus does on a content conflict."
  2)

(defn ^{:stratum 0} enumerate-conflicts
  "Parse `git ls-files --unmerged -z` output into a per-path summary
   `[{:path <path> :stages [<stage>...]}]`.

   `git ls-files --unmerged` emits one line per stage entry per
   conflicted path (typically stages 1/2/3 = base/ours/theirs); we
   collapse to one entry per path with the observed stages so the
   resolution sub-workflow (Stage 2) sees each conflicted path once
   alongside which stages git surfaced for it.

   `-z` keeps paths verbatim. Without it git C-quotes names with
   non-ASCII bytes, double quotes, backslashes or control characters,
   and no file in the worktree has the quoted name."
  [worktree-path]
  (let [r (merge-git/run-git worktree-path "ls-files" "--unmerged" "-z")
        lines (when (zero? (:exit r))
                (->> (str/split (str (:out r)) #"\u0000")
                     (remove empty?)))]
    (->> lines
         (map anomaly/parse-unmerged-line)
         anomaly/summarize-conflicts-by-path)))

(defn ^{:stratum 0} head-sha-or-anomaly
  "After a merge invocation succeeds, read HEAD and return either a
   response/success with the commit sha or the head-read-failed
   anomaly. Shared between :git-merge and :sequential-merge happy
   paths. Uses `head-read-failed-anomaly` (not `ref-write-failed-anomaly`)
   because no ref write has been attempted yet — the misuse would
   mislead operators with an irrelevant message and nil ref/sha
   fields."
  [worktree-path task-id]
  (let [head (merge-git/run-git worktree-path "rev-parse" "HEAD")]
    (if (zero? (:exit head))
      (response/success {:commit-sha (str/trim (:out head))} nil)
      (anomaly/head-read-failed-anomaly task-id head))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} merge-failure-anomaly
  "Classify a non-zero `git merge` exit code:
   - If the merge did not run because of the config check, return
     `config-refusal-anomaly`'s.
   - If the index has unmerged entries, the merge produced conflict
     markers — return the conflict-anomaly so the resolution loop
     can attempt to fix it.
   - Otherwise, git failed for an infrastructure reason (fatal
     error, dirty worktree, etc.) — return the merge-fatal anomaly
     so the operator sees the real cause without it being masked
     by the resolution loop's generic unresolvable terminal.

   `git merge`'s exit code is documented as 1 for conflicts but
   other versions/conditions can return non-zero without conflicts;
   the unmerged-index check is the reliable signal."
  [worktree-path task-id strategy parents input-key git-result]
  (or (anomaly/config-refusal-anomaly task-id git-result)
      (let [conflicts (enumerate-conflicts worktree-path)]
        (if (seq conflicts)
          (anomaly/conflict-anomaly task-id strategy parents conflicts input-key git-result)
          (anomaly/merge-fatal-anomaly task-id strategy parents input-key git-result)))))

(defn ^{:stratum 1} octopus-refused?
  "True when OUTCOME, the :git-merge result over PARENTS, is octopus
   giving up: git exits 2 and puts the worktree back, which leaves no
   conflict markers to resolve."
  [parents outcome]
  (and (anomaly/needs-octopus-strategy? parents)
       (= :anomalies/dag-multi-parent-merge-failed (:anomaly/category outcome))
       (= strategy-failed-exit (:git/exit-code outcome))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-git-merge!
  "The :git-merge strategy: a single git merge invocation against the
   collapsed parent set. Selects ort for 2 effective parents, octopus
   for 3+. Spec §4.1."
  [worktree-path task-id parents input-key strategy]
  (let [rest-parents (rest parents)
        message (anomaly/deterministic-merge-message task-id parents)
        merge-args (concat ["merge" "-s" (anomaly/merge-strategy-name parents)]
                           (anomaly/pinned-merge-flags message)
                           (map :commit-sha rest-parents))
        r (apply merge-git/run-git worktree-path merge-args)]
    (if (zero? (:exit r))
      (head-sha-or-anomaly worktree-path task-id)
      (merge-failure-anomaly worktree-path task-id strategy parents
                             input-key r))))

(defn ^{:stratum 2} run-sequential-merge!
  "The :sequential-merge strategy: pairwise merges in plan-declaration
   order, from `first-step` on. Step k is a two-parent `ort` merge of
   parent k into HEAD, so N parents take steps 1 through N-1. Spec §4.2.

   Returns response/success with HEAD's sha once the last step has
   merged, or the anomaly of the first step that fails, with that step
   as `:merge/step`. Once a conflict at step k is resolved and
   committed, a call from step k+1 merges the remaining parents onto
   the resolution commit. The anomaly's :merge/strategy is STRATEGY,
   which is :git-merge when octopus refused, so downstream consumers
   see what the plan asked for."
  [worktree-path task-id parents input-key strategy first-step]
  (let [total-steps (dec (count parents))]
    (loop [step first-step]
      (if (> step total-steps)
        (head-sha-or-anomaly worktree-path task-id)
        (let [parent (nth parents step)
              message (anomaly/sequential-step-message task-id step total-steps parent)
              merge-args (concat ["merge" "-s" "ort"]
                                 (anomaly/pinned-merge-flags message)
                                 [(:commit-sha parent)])
              r (apply merge-git/run-git worktree-path merge-args)]
          (if (zero? (:exit r))
            (recur (inc step))
            (assoc (merge-failure-anomaly worktree-path task-id strategy parents
                                          input-key r)
                   :merge/step step)))))))
