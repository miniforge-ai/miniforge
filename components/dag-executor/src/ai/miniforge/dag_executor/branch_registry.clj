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
(ns ai.miniforge.dag-executor.branch-registry
  "Per-task branch registry (`task-id → branch-info`) so a DAG task's scratch
   worktree forks off its dependencies' persisted branches, not the spec
   branch. Pure values; the orchestrator owns the atom. A single-parent base
   resolves here; a multi-parent task gets the pure inputs to the
   orchestrator's `merge-parent-branches!` (I-DAG-MULTI-PARENT-MERGE.md §3.2)."
  (:require [clojure.string :as str])
  (:import (java.security MessageDigest)))

;------------------------------------------------------------------------------ Layer 0

;; Registry primitives — value-in / value-out
(defn ^{:stratum 0} create-registry
  "Build an empty registry. The returned value is meant to be wrapped in an
   atom by the orchestrator and threaded on context as
   `:dag/branch-registry`. Per-workflow scope keeps concurrent runs
   isolated — no global state."
  []
  {})

(defn ^{:stratum 0} register-branch
  "Record `task-id → branch-info` in the registry.

   `branch-info` is a map with at minimum a `:branch` string. Any extra keys
   (`:commit-sha`, `:bundle-path`, …) flow through unchanged so the
   orchestrator can carry richer provenance without this layer caring.

   Idempotent on re-register: the most recent registration wins. Re-runs of
   the same task-id (rare but possible under retry) replace rather than
   accumulate."
  [registry task-id branch-info]
  (assoc registry task-id branch-info))

(defn ^{:stratum 0} lookup-branch
  "Return the `branch-info` map for `task-id`, or nil when unknown.

   nil is meaningful: it indicates the task hasn't completed yet (either
   genuinely upstream pending, or the prior task failed without persisting).
   Resolution treats nil as 'no dependency met' and falls back to the
   default branch."
  [registry task-id]
  (get registry task-id))

(defn ^{:stratum 0} multi-parent?
  "True when `task-deps` declares more than one dependency.

   Callers gate on this BEFORE choosing between `resolve-base-branch`
   (single-parent fast path, returns a branch string) and
   `resolve-multi-parent-base` (returns the v2 ordered-parents shape)."
  [task-deps]
  (> (count task-deps) 1))

(defn- ^{:stratum 0} multi-parent-base-error
  [task-deps]
  (IllegalArgumentException.
   (str "resolve-base-branch takes at most one dependency, got "
        (pr-str (vec task-deps))
        "; a multi-parent task forks off merge-parent-branches!'s merge")))

(defn ^{:stratum 0} collapse-duplicate-tips
  "Drop later parents whose `:commit-sha` matches an earlier parent's
   `:commit-sha`.

   Returns:

       {:parents   [<surviving parents in original order>]
        :collapsed [{:dropped <task-id> :duplicate-of <task-id>}]}

   `:order` indices on the surviving parents are unchanged so callers
   can detect collapse by comparing input/output counts.

   Treats nil `:commit-sha` as 'unknown' — never collapses against an
   unknown SHA. Callers that want strict collapse should ensure SHAs
   are populated first."
  [parents]
  (loop [remaining parents
         seen-shas {}                   ; commit-sha → task-id (the absorber)
         survivors (transient [])
         collapsed (transient [])]
    (if-let [p (first remaining)]
      (let [sha (:commit-sha p)]
        (if (and (some? sha) (contains? seen-shas sha))
          (recur (rest remaining)
                 seen-shas
                 survivors
                 (conj! collapsed {:dropped       (:task/id p)
                                   :duplicate-of  (get seen-shas sha)}))
          (recur (rest remaining)
                 (if (some? sha) (assoc seen-shas sha (:task/id p)) seen-shas)
                 (conj! survivors p)
                 collapsed)))
      {:parents   (persistent! survivors)
       :collapsed (persistent! collapsed)})))

(defn- ^{:stratum 0} hex-digest
  "SHA-256 hex digest of a UTF-8-encoded string. Used for input-key."
  [^String s]
  (let [md (MessageDigest/getInstance "SHA-256")
        bs (.digest md (.getBytes s "UTF-8"))]
    (apply str (map #(format "%02x" %) bs))))

;------------------------------------------------------------------------------ Layer 1

;; Resolution — dep set → base branch decision
(defn ^{:stratum 1} resolve-base-branch
  "Decide which branch a task's scratch worktree should be forked from.

   Three cases:
   - Zero deps: return `default-branch` (the spec branch). Backward-
     compatible — root tasks behave exactly as before this registry
     existed.
   - One dep: return the dep's `:branch` from the registry, or
     `default-branch` if the dep hasn't completed yet (treat 'not yet
     persisted' the same as 'no dependency' rather than blocking — the
     scheduler is responsible for ordering).
   - Multiple deps: throw IllegalArgumentException. A multi-parent task
     forks off a merge of its parents' branches, which the orchestrator's
     `merge-parent-branches!` builds from `resolve-multi-parent-base`;
     callers check `multi-parent?` first and never reach this case."
  [registry task-deps default-branch]
  (let [deps (vec task-deps)]
    (cond
      (zero? (count deps))
      default-branch

      (= 1 (count deps))
      (or (:branch (lookup-branch registry (first deps)))
          default-branch)

      :else
      (throw (multi-parent-base-error deps)))))

(defn ^{:stratum 1} resolve-pr-base-branch
  "Decide which branch a task's RELEASE PR should target (its base).

   Distinct from `resolve-base-branch`, which returns the LOCAL worktree
   fork point (`:branch`, e.g. a `task-XXXX` scratch branch that never
   leaves the host). The PR base must be the dep's PUSHED branch
   (`:pr-branch`, the `mf/...` branch the dep's release published to the
   remote) so a chained task's PR stacks on the parent's published branch
   and `origin/<base>` actually resolves.

   Falls back to `default-branch` for root tasks (0 deps), a dep that
   hasn't released yet, or a dep that recorded no pushed branch. Multi-dep
   tasks also fall back to the default (stacked PRs are single-parent;
   multi-parent worktrees go through the merge path)."
  [registry task-deps default-branch]
  (let [deps (vec task-deps)]
    (if (= 1 (count deps))
      (or (:pr-branch (lookup-branch registry (first deps))) default-branch)
      default-branch)))

(defn- ^{:stratum 1} fan-in-entry
  [task]
  (let [deps (vec (:task/dependencies task))]
    (when (multi-parent? deps)
      {:task/id (:task/id task)
       :dep-count (count deps)
       :dependencies deps})))

;; Multi-parent base resolution primitives (v2)
;;
;; These are pure-data inputs to the orchestrator's git-using
;; `merge-parent-branches!`. The split is deliberate: ancestor collapse
;; needs git (`git merge-base --is-ancestor`) and lives in the
;; orchestrator; everything before that lives here.
;;
;; See specs/informative/I-DAG-MULTI-PARENT-MERGE.md §3.2 for the full
;; algorithm.
(defn ^{:stratum 1} resolve-multi-parent-base
  "Build the ordered, SHA-pinned parent list for a multi-parent task.

   Returns:

       {:merge/parents
         [{:task/id <id> :branch <name> :commit-sha <sha> :order N}]}

   Parents appear in `task-deps` declaration order (the user-controlled
   ordering source per spec §3.1). The orchestrator's git layer is
   responsible for ancestor collapse (which needs `git merge-base
   --is-ancestor`); this function returns the full pre-collapse list.

   Uses the `:commit-sha` key to match the existing branch/workspace
   plumbing convention (`workspace.clj`'s persist result, the OCI/docker
   adapters, etc. all use `:commit-sha`). The orchestrator must register
   each completed task's commit SHA under that key.

   Any dep not registered yet is skipped — same fail-soft posture as
   `resolve-base-branch`'s single-parent path. The orchestrator can
   detect this via the `:order` indices: if the count of returned
   parents differs from `(count task-deps)`, some deps were missing,
   and the orchestrator can either fall back to the spec branch or
   surface an anomaly per its policy.

   Returns nil when zero deps would resolve (caller should use the
   single-parent fast path before calling)."
  [registry task-deps]
  (let [resolved (->> task-deps
                      (map-indexed (fn [order task-id]
                                     (when-let [info (lookup-branch registry task-id)]
                                       {:task/id    task-id
                                        :branch     (:branch info)
                                        :commit-sha (:commit-sha info)
                                        :order      order})))
                      (keep identity)
                      vec)]
    (when (seq resolved)
      {:merge/parents resolved})))

(defn ^{:stratum 1} compute-input-key
  "Deterministic idempotency hash for a multi-parent merge.

   Per spec §3.2 step 6, the key is computed from
   `[task-id, strategy, ordered parent SHAs]`. Same inputs always
   produce the same key; different inputs always produce different
   keys (probabilistically — SHA-256 collision resistance).

   Used to name the merge ref:
   `refs/miniforge/dag-base/<run-id>/<task-id>/<input-key>`. Replays of
   the same effective input reuse the same ref instead of accumulating
   new ones.

   Truncated to 16 hex chars (64 bits) — enough collision resistance
   for the per-task ref namespace, short enough to read in logs.

   Throws when any parent's `:commit-sha` is nil — this is a
   programming error (the orchestrator must populate commit SHAs
   before computing the key) and silently producing a key from an
   ambiguous input would let two genuinely different merges collide
   on the same ref. `pr-str` is used per-component so the
   canonical encoding stays unambiguous across all input types."
  [task-id strategy parents]
  (when-let [missing (seq (filter (comp nil? :commit-sha) parents))]
    (throw (ex-info "compute-input-key: parent commit-sha is nil"
                    {:task-id task-id
                     :strategy strategy
                     :parents-with-nil-sha (mapv :task/id missing)})))
  (let [canonical (str/join "|"
                            [(pr-str task-id)
                             (pr-str strategy)
                             (str/join "," (map (comp pr-str :commit-sha) parents))])]
    (subs (hex-digest canonical) 0 16)))

;------------------------------------------------------------------------------ Layer 2

;; Plan shape — which tasks take the multi-parent merge path
(defn ^{:stratum 2} fan-in-tasks
  [tasks]
  (into [] (keep fan-in-entry) tasks))

;------------------------------------------------------------------------------ Rich Comment
(comment

  (-> (create-registry)
      (register-branch :a {:branch "task-a"})
      (register-branch :b {:branch "task-b" :commit-sha "abc"}))
  ;; => {:a {:branch "task-a"}, :b {:branch "task-b" :commit-sha "abc"}}

  (resolve-base-branch (register-branch (create-registry) :a {:branch "task-a"})
                       [:a]
                       "main")
  ;; => "task-a"

  (resolve-base-branch (create-registry) [] "main")
  ;; => "main"  (zero deps)

  (resolve-base-branch (create-registry) [:a] "main")
  ;; => "main"  (single dep, not yet registered, falls back)

  (resolve-base-branch (create-registry) [:a :b] "main")
  ;; => throws IllegalArgumentException — multi-parent tasks fork off
  ;;    merge-parent-branches!'s merge

  (fan-in-tasks [{:task/id :a :task/dependencies []}
                 {:task/id :b :task/dependencies [:a]}
                 {:task/id :c :task/dependencies [:a]}])
  ;; => [] — tree is a forest

  (fan-in-tasks [{:task/id :a :task/dependencies []}
                 {:task/id :b :task/dependencies [:a]}
                 {:task/id :c :task/dependencies [:a :b]}])
  ;; => [{:task/id :c :dep-count 2 :dependencies [:a :b]}]

  :leave-this-here)
