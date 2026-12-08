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
  "Per-task branch registry for DAG sub-workflows.

   Maps `task-id → branch-info` so a downstream task's scratch worktree can
   be acquired off its dependency's persisted branch instead of the spec
   branch. Closes the gap surfaced by the 2026-04-30 dogfood: 6 DAG tasks
   ran with declared dependencies but each was acquired off the same base,
   so 4 of them independently rewrote `components/classification/engine.clj`
   because no agent ever saw the prior task's output.

   Pure data + pure functions. The atom that holds the registry lives in
   the orchestrator's per-workflow context, not here — the orchestrator
   does the single `(swap! reg register-branch ...)` per completed task,
   from one helper (`register-batch-branches!` in dag-orchestrator),
   which keeps mutation confined to one call site and simplifies
   reasoning about concurrent sub-workflows.

   Layer 0: Pure registry operations (create / register / lookup)
   Layer 1: Resolution (turn a task's dep set into a base-branch decision)
   Layer 2: Forest validation. v1 used these as a hard plan-time gate;
            v2 (per I-DAG-MULTI-PARENT-MERGE.md) drops the gate. As of
            this Stage 1A, however, the orchestrator still calls
            `validate-dag-forest` for plan-time rejection — the gate
            is dropped in Stage 1B, alongside the orchestrator wiring
            that consumes Layer 3. After 1B these become informational
            helpers for plan-quality reporting.
   Layer 3: Multi-parent base resolution primitives (v2 — pure-data
            inputs to the orchestrator's git-using `merge-parent-branches!`).
            Helpers ship in 1A; orchestrator consumes them in 1B."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.messages.interface :as messages]
            [clojure.string :as str])
  (:import (java.security MessageDigest)))

;------------------------------------------------------------------------------ Layer 0

;------------------------------------------------------------------------------ Translator
;; All user-facing strings — even ones that only ever flow into anomaly
;; payloads or logs — go through the message catalog so they can be
;; localized later without touching code.
(def ^{:stratum 0} ^:private t
  (messages/create-translator
    "config/dag-executor/branch_registry/messages/en-US.edn"
    :dag-executor.branch-registry/messages))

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

;; Resolution — dep set → base branch decision
(def ^{:stratum 0} ^:private dag-non-forest-anomaly
  "Canonical `:anomaly/subtype` keyword for the multi-parent / non-forest
   anomaly emitted by this brick. Kept as the legacy `:anomalies/*`
   namespace verbatim per the anomaly-convergence runbook (the legacy
   category keyword IS the subtype after the W2 flip)."
  :anomalies/dag-non-forest)

(def ^{:stratum 0} ^:private dag-non-forest-anomaly-type
  "Generic `:anomaly/type` for non-forest anomalies. Per the
   `docs/runbooks/anomaly-convergence.md` map,
   `:anomalies/dag-non-forest` is one of the dag-executor's custom
   subtypes that classifies as `:conflict` (the plan asserts a shape the
   runtime cannot reconcile single-parent execution against)."
  :conflict)

;; Plan-time forest validation — reject non-forests before any task runs
(defn- ^{:stratum 0} multi-parent-tasks
  "Walk a task seq and pick out any task with more than one dependency.

   Each entry in the returned vector carries enough provenance for the
   error message (`:task/id`, `:dep-count`, `:dependencies`) so the user
   can locate the offending node in the plan."
  [tasks]
  (->> tasks
       (keep (fn [task]
               (let [deps (vec (:task/dependencies task))]
                 (when (> (count deps) 1)
                   {:task/id (:task/id task)
                    :dep-count (count deps)
                    :dependencies deps}))))
       vec))

;; Multi-parent base resolution primitives (v2)
;;
;; These are pure-data inputs to the orchestrator's git-using
;; `merge-parent-branches!`. The split is deliberate: ancestor collapse
;; needs git (`git merge-base --is-ancestor`) and lives in the
;; orchestrator; everything before that lives here.
;;
;; See specs/informative/I-DAG-MULTI-PARENT-MERGE.md §3.2 for the full
;; algorithm.
(defn ^{:stratum 0} multi-parent?
  "True when `task-deps` declares more than one dependency.

   Callers gate on this BEFORE choosing between `resolve-base-branch`
   (single-parent fast path, returns a branch string) and
   `resolve-multi-parent-base` (returns the v2 ordered-parents shape)."
  [task-deps]
  (> (count task-deps) 1))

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

(defn- ^{:stratum 1} non-forest-anomaly
  "Build the canonical anomaly map for a multi-parent task.

   Returned as data (not thrown) at the resolve boundary so the
   orchestrator can short-circuit the workflow with the same anomaly
   shape downstream consumers (evidence bundle, dashboard) already
   expect from other anomaly emitters.

   W2 convergence: produces a canonical `ai.miniforge.anomaly` map with
   `:anomaly/type :conflict` and the legacy category keyword preserved
   verbatim as `:anomaly/subtype`. The multi-parent domain payload
   (`:task/dependencies`) is flattened under `:anomaly/data` per the
   batch-2 domain-flatten precedent (key name unchanged so telemetry
   survives once consumers migrate their reads)."
  [task-deps]
  (anomaly/sub-anomaly dag-non-forest-anomaly-type
                       dag-non-forest-anomaly
                       (t :resolve/multi-parent)
                       {:task/dependencies (vec task-deps)}))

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

(defn ^{:stratum 1} resolve-error?
  "True for `resolve-base-branch` outputs that represent an anomaly rather
   than a usable branch name. Lets callers branch on the result without
   coupling to the anomaly shape.

   Post-W2 the anomaly carries the legacy category keyword verbatim as
   `:anomaly/subtype` on a canonical `ai.miniforge.anomaly` map; this
   predicate reads the subtype directly. The producer is own-brick, so a
   single-shape read is sufficient — no upstream-of-uncertain-shape
   dual-predicate."
  [resolved]
  (and (map? resolved)
       (= dag-non-forest-anomaly (:anomaly/subtype resolved))))

(defn ^{:stratum 1} validate-forest
  "Return nil when the dependency graph is a forest (every task has ≤1
   parent), or an `:anomalies/dag-non-forest` anomaly map listing the
   offending tasks otherwise.

   Called by the orchestrator before any task starts so non-forest plans
   fail loud at plan-validation time rather than after some tasks have
   already burned tokens. v1 single-parent restriction; multi-parent
   merge strategy belongs in a follow-up spec.

   `tasks` is the sequence of plan task maps, each with at minimum
   `:task/id` and `:task/dependencies`."
  [tasks]
  (let [violations (multi-parent-tasks tasks)]
    (when (seq violations)
      (anomaly/sub-anomaly dag-non-forest-anomaly-type
                           dag-non-forest-anomaly
                           (t :validate/multi-parent)
                           {:multi-parent-tasks violations}))))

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

(defn ^{:stratum 2} resolve-base-branch
  "Decide which branch a task's scratch worktree should be forked from.

   Three cases:
   - Zero deps: return `default-branch` (the spec branch). Backward-
     compatible — root tasks behave exactly as before this registry
     existed.
   - One dep: return the dep's `:branch` from the registry, or
     `default-branch` if the dep hasn't completed yet (treat 'not yet
     persisted' the same as 'no dependency' rather than blocking — the
     scheduler is responsible for ordering).
   - Multiple deps: return the `:anomalies/dag-non-forest` anomaly map.
     The orchestrator surfaces this at plan-validation time so callers
     can linearize or split; v1 explicitly excludes multi-parent DAGs
     until a follow-up settles on a merge strategy."
  [registry task-deps default-branch]
  (let [deps (vec task-deps)]
    (cond
      (zero? (count deps))
      default-branch

      (= 1 (count deps))
      (or (:branch (lookup-branch registry (first deps)))
          default-branch)

      :else
      (non-forest-anomaly deps))))

(defn ^{:stratum 2} forest?
  "Predicate form of `validate-forest`. True when the DAG is a forest."
  [tasks]
  (nil? (validate-forest tasks)))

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
  ;; => {:anomaly/type :conflict
  ;;     :anomaly/subtype :anomalies/dag-non-forest
  ;;     :anomaly/message "..."
  ;;     :anomaly/data {:task/dependencies [:a :b]}
  ;;     :anomaly/at  #inst "..."}

  (validate-forest [{:task/id :a :task/dependencies []}
                    {:task/id :b :task/dependencies [:a]}
                    {:task/id :c :task/dependencies [:a]}])
  ;; => nil — tree is a forest

  (validate-forest [{:task/id :a :task/dependencies []}
                    {:task/id :b :task/dependencies [:a]}
                    {:task/id :c :task/dependencies [:a :b]}])
  ;; => {:anomaly/type :conflict
  ;;     :anomaly/subtype :anomalies/dag-non-forest
  ;;     :anomaly/message "..."
  ;;     :anomaly/data
  ;;       {:multi-parent-tasks
  ;;          [{:task/id :c :dep-count 2 :dependencies [:a :b]}]}
  ;;     :anomaly/at #inst "..."}

  :leave-this-here)
