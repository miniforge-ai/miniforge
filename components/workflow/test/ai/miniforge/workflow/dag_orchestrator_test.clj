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
(ns ai.miniforge.workflow.dag-orchestrator-test
  "Tests for DAG orchestrator: stratum wiring, conflict-aware batching,
   plan-to-DAG conversion with new decomposition fields and creator deps
   for bricks the plan creates, per-task base
   branch chaining, forest validation at plan time, artifact-of-record
   selection across multi-iteration repair cycles, and per-task event
   emission on both success and failure paths."
  (:require
   [babashka.fs :as fs]
   [clojure.test :refer [deftest testing is]]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.workflow.dag-orchestrator :as dag-orch]
   [ai.miniforge.workflow.dag-loop :as dag-loop]
   [ai.miniforge.workflow.dag-resilience :as resilience]
   [ai.miniforge.workflow.isolation-test-support :as isolation]))

;------------------------------------------------------------------------------ Layer 0

;; Test fixtures
(def ^{:stratum 0} id-a (random-uuid))

(def ^{:stratum 0} id-b (random-uuid))

(def ^{:stratum 0} id-c (random-uuid))

(def ^{:stratum 0} id-d (random-uuid))

(def ^{:stratum 0} ^:private detached-spec-branch
  "Spec branch of a run from a detached checkout: what
   `git rev-parse --abbrev-ref HEAD` prints when no branch is checked out."
  "HEAD")

;; Per-task base branch chaining — `task-sub-opts` resolves the right
;; base branch from the per-workflow registry so a downstream task's
;; sub-workflow forks off its dependency's persisted branch instead of
;; the spec branch.
(defn- ^{:stratum 0} registry-context
  "Build a context with a populated branch registry. `entries` is a map of
   `task-id → {:branch ...}`. Returns the context map (not the atom) so
   tests reuse it for `task-sub-opts` calls."
  [entries default-branch]
  (let [reg (atom (reduce-kv dag/register-branch
                             (dag/create-branch-registry)
                             entries))]
    {:dag/branch-registry reg
     :execution/opts {:branch default-branch}}))

(defn- ^{:stratum 0} make-task-def
  "Build a task-def map for `task-sub-opts` tests.
   `:task/deps` defaults to [] for root (no-dependency) tasks."
  ([id description] (make-task-def id description []))
  ([id description deps]
   {:task/id          id
    :task/description description
    :task/deps        deps}))

(defn- ^{:stratum 0} spec-run-context [intent]
  {:execution/input {:intent intent}})

(defn- ^{:stratum 0} dag-run-context [create-pr? phases]
  {:execution/opts {:create-pr? create-pr?}
   :execution/workflow {:workflow/pipeline (mapv #(hash-map :phase %) phases)}})

(defn- ^{:stratum 0} task-create-pr [run-opts task-def]
  (:create-pr? (dag-orch/task-sub-opts {:execution/opts run-opts} task-def)))

(defn- ^{:stratum 0} make-plan-task
  "Build a plan-task map for `execute-plan-as-dag` tests.
   `:task/type` is always `:implement`; `:task/dependencies` defaults to []."
  ([id description] (make-plan-task id description []))
  ([id description dependencies]
   {:task/id           id
    :task/description  description
    :task/type         :implement
    :task/dependencies dependencies}))

;------------------------------------------------------------------------------ aggregate-results — metrics rollup across ok + err
;; Cost-USD assertions tolerate IEEE-754 rounding because :cost-usd is
;; a double in this layer. 0.01 + 0.03 in IEEE doubles ≈
;; 0.039999999999999994 — direct = comparison flakes per host. A
;; sub-cent epsilon is well below any rollup precision a caller
;; relies on.
(def ^{:stratum 0} ^:private cost-usd-epsilon 1.0e-6)

;; Test fixtures lifted into named data so the assertion shape and
;; the input shape can be read together. Lets each row's metrics
;; carry semantic meaning beyond raw integers in deftest body.
(def ^{:stratum 0} ^:private aggregate-rollup-fixture
  {:ok    {:tokens 1000 :cost-usd 0.01 :duration-ms 5000}
   :err   {:tokens 2500 :cost-usd 0.03 :duration-ms 12000}
   :sum   {:tokens 3500 :cost-usd 0.04 :duration-ms 17000}})

(deftest ^{:stratum 0} aggregate-results-handles-missing-metrics-gracefully-test
  (testing "Tasks with no :metrics key on either ok or err shape
            contribute zero rather than throwing or producing nil
            sums. Older callers that build dag/ok without :metrics
            (placeholder paths) must keep working."
    (let [no-metrics-ok  (dag/ok  {:status :implemented :artifacts []})
          no-metrics-err (dag/err :task-execution-failed "boom" {})
          mixed          {:t1 no-metrics-ok :t2 no-metrics-err}
          agg            (dag-orch/aggregate-results mixed)]
      (is (= 0 (:total-tokens agg)))
      (is (= 0.0 (:total-cost agg)))
      (is (= 0 (:total-duration agg))))))

;; emit-batch-events! per-task event emission
;;
;; Stub at the resilience emit fns rather than the event-stream
;; interface — the orchestrator's contract is "call the right emit
;; fn with the right args"; what those fns do with publish! is the
;; resilience namespace's concern.
;; Number of tasks in the all-success and all-failure emit-batch test fixtures.
;; Both tests build a results map of {id-a ..., id-b ...} — two tasks — so
;; "all tasks completed" and "all tasks failed" both expect this count.
(def ^{:stratum 0} ^:private emit-batch-task-count 2)

;; Sentinel for the complementary side of a one-sided batch (i.e. when all
;; tasks succeed the failure count is zero, and vice-versa).
(def ^{:stratum 0} ^:private emit-batch-no-calls 0)

(def ^{:stratum 0} ^:private checked-out-branch
  "Branch the host checkout has out, ahead of the spec branch."
  "feature")

(defn- ^{:stratum 0} commit-brick!
  "Commit a `deps.edn` for BRICK-DIR on the branch checked out in the
   repository at ROOT."
  [root brick-dir]
  (let [deps-file (str brick-dir "/deps.edn")]
    (fs/create-dirs (fs/path root brick-dir))
    (spit (str (fs/path root deps-file)) "{}\n")
    (isolation/git! (isolation/launch-env) root "add" deps-file)
    (isolation/git! (isolation/launch-env) root "commit" "--quiet" "--no-verify" "-m" brick-dir)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} task-def-with-files [files]
  (assoc (make-task-def id-a "A") :task/exclusive-files files))

(deftest ^{:stratum 1} plan-to-dag-tasks-adds-creator-deps-test
  (testing "given index-quality on the spec branch, canary only on the checked-out branch → only canary's user gains an edge"
    (let [root (isolation/temp-root!)
          plan {:plan/id (random-uuid)
                :plan/tasks [{:task/id :canary
                              :task/exclusive-files ["components/canary/deps.edn"]}
                             {:task/id :uses-canary
                              :task/description "Calls canary.interface/run-canary."}
                             {:task/id :index-quality
                              :task/exclusive-files ["components/index-quality/deps.edn"]}
                             {:task/id :uses-index-quality
                              :task/description "Calls index-quality.interface."}]}
          context {:execution/repo-path root
                   :execution/opts {:branch isolation/host-branch}}]
      (try
        (isolation/init-host-repo! root)
        (commit-brick! root "components/index-quality")
        (isolation/git! (isolation/launch-env) root "checkout" "--quiet" "-b" checked-out-branch)
        (commit-brick! root "components/canary")
        (let [tasks (dag-orch/plan->dag-tasks plan context)]
          (is (= {:canary [] :uses-canary [:canary]
                  :index-quality [] :uses-index-quality []}
                 (->> tasks
                      (map (juxt :task/id :task/deps))
                      (into {}))))
          (is (= {:canary 3 :uses-canary 2 :index-quality 3 :uses-index-quality 3}
                 (into {} (map (juxt :task/id (comp count :task/other-plan-tasks))) tasks))
              "the task the added edge gives a dependency does not list that dependency"))
        (finally
          (isolation/delete-tree! root))))))

;; wire-stratum-deps tests
(deftest ^{:stratum 1} wire-stratum-deps-no-strata-test
  (testing "no-op when no tasks have :task/stratum"
    (let [tasks [{:task/id id-a :task/deps []}
                 {:task/id id-b :task/deps []}]]
      (is (= tasks (dag-orch/wire-stratum-deps tasks))))))

(deftest ^{:stratum 1} wire-stratum-deps-wires-across-strata-test
  (testing "stratum-1 tasks auto-depend on all stratum-0 tasks"
    (let [tasks [{:task/id id-a :task/deps [] :task/stratum 0}
                 {:task/id id-b :task/deps [] :task/stratum 0}
                 {:task/id id-c :task/deps [] :task/stratum 1}]
          result (dag-orch/wire-stratum-deps tasks)
          c-deps (:task/deps (nth result 2))]
      (is (= [id-a id-b] c-deps)))))

(deftest ^{:stratum 1} wire-stratum-deps-preserves-explicit-deps-test
  (testing "tasks with explicit deps are not overwritten"
    (let [tasks [{:task/id id-a :task/deps [] :task/stratum 0}
                 {:task/id id-b :task/deps [id-a] :task/stratum 1}]
          result (dag-orch/wire-stratum-deps tasks)
          b-deps (:task/deps (nth result 1))]
      (is (= [id-a] b-deps)))))

(deftest ^{:stratum 1} wire-stratum-deps-three-strata-test
  (testing "stratum-2 depends on stratum-1, not stratum-0"
    (let [tasks [{:task/id id-a :task/deps [] :task/stratum 0}
                 {:task/id id-b :task/deps [] :task/stratum 1}
                 {:task/id id-c :task/deps [] :task/stratum 2}]
          result (dag-orch/wire-stratum-deps tasks)]
      (is (= [id-a] (:task/deps (nth result 1))))
      (is (= [id-b] (:task/deps (nth result 2)))))))

;; select-non-conflicting-batch tests
(deftest ^{:stratum 1} select-non-conflicting-batch-no-files-test
  (testing "selects all when no exclusive-files declared"
    (let [tasks [[id-a {:task/id id-a}]
                 [id-b {:task/id id-b}]
                 [id-c {:task/id id-c}]]
          batch (dag-loop/select-non-conflicting-batch tasks 4)]
      (is (= 3 (count batch))))))

(deftest ^{:stratum 1} select-non-conflicting-batch-respects-max-test
  (testing "respects max-parallel limit"
    (let [tasks [[id-a {:task/id id-a}]
                 [id-b {:task/id id-b}]
                 [id-c {:task/id id-c}]]
          batch (dag-loop/select-non-conflicting-batch tasks 2)]
      (is (= 2 (count batch))))))

(deftest ^{:stratum 1} select-non-conflicting-batch-skips-conflicts-test
  (testing "skips tasks with overlapping exclusive-files"
    (let [tasks [[id-a {:task/id id-a
                        :task/exclusive-files ["src/foo.clj" "src/bar.clj"]}]
                 [id-b {:task/id id-b
                        :task/exclusive-files ["src/bar.clj" "src/baz.clj"]}]
                 [id-c {:task/id id-c
                        :task/exclusive-files ["src/qux.clj"]}]]
          batch (dag-loop/select-non-conflicting-batch tasks 4)
          selected-ids (set (map first batch))]
      ;; a and c should be selected; b conflicts with a on src/bar.clj
      (is (contains? selected-ids id-a))
      (is (not (contains? selected-ids id-b)))
      (is (contains? selected-ids id-c)))))

(deftest ^{:stratum 1} select-non-conflicting-batch-mixed-declared-test
  (testing "tasks without exclusive-files don't conflict with anything"
    (let [tasks [[id-a {:task/id id-a
                        :task/exclusive-files ["src/foo.clj"]}]
                 [id-b {:task/id id-b}]
                 [id-c {:task/id id-c
                        :task/exclusive-files ["src/foo.clj"]}]]
          batch (dag-loop/select-non-conflicting-batch tasks 4)
          selected-ids (set (map first batch))]
      ;; a and b selected; c conflicts with a
      (is (contains? selected-ids id-a))
      (is (contains? selected-ids id-b))
      (is (not (contains? selected-ids id-c))))))

;; plan->dag-tasks integration tests
(deftest ^{:stratum 1} plan-to-dag-tasks-forwards-new-fields-test
  (testing "component and exclusive-files are forwarded to DAG tasks"
    (let [plan {:plan/id (random-uuid)
                :plan/name "test"
                :plan/tasks [{:task/id id-a
                              :task/description "Agent work"
                              :task/type :implement
                              :task/component "agent"
                              :task/exclusive-files ["components/agent/src/foo.clj"]
                              :task/stratum 0}]}
          dag-tasks (dag-orch/plan->dag-tasks plan {})
          task (first dag-tasks)]
      (is (= "agent" (:task/component task)))
      (is (= ["components/agent/src/foo.clj"] (:task/exclusive-files task)))
      (is (= 0 (:task/stratum task))))))

(defn- ^{:stratum 1} fan-in-dag-task
  "The DAG task `plan->dag-tasks` makes of a :fan-in plan task carrying
   `dependencies` and `extra` keys, over the root tasks :zeta, :alpha
   and :mid — listed so declaration order is not `str` order."
  ([dependencies] (fan-in-dag-task dependencies {}))
  ([dependencies extra]
   (let [fan-in (merge (make-plan-task :fan-in "Fan-in" dependencies) extra)
         plan {:plan/id (random-uuid)
               :plan/tasks [(make-plan-task :zeta "Zeta")
                            (make-plan-task :alpha "Alpha")
                            (make-plan-task :mid "Mid")
                            fan-in]}]
     (last (dag-orch/plan->dag-tasks plan {})))))

(deftest ^{:stratum 1} plan-to-dag-tasks-stratum-wiring-integration-test
  (testing "stratum deps are auto-wired during plan->dag-tasks conversion"
    (let [plan {:plan/id (random-uuid)
                :plan/name "multi-stratum"
                :plan/tasks [{:task/id id-a
                              :task/description "Foundation"
                              :task/type :implement
                              :task/stratum 0}
                             {:task/id id-b
                              :task/description "Depends on foundation"
                              :task/type :implement
                              :task/stratum 1}]}
          dag-tasks (dag-orch/plan->dag-tasks plan {})
          task-b (second dag-tasks)]
      (is (= [id-a] (:task/deps task-b))))))

(deftest ^{:stratum 1} plan-to-dag-tasks-backward-compat-test
  (testing "plan without new fields still converts correctly"
    (let [plan {:plan/id (random-uuid)
                :plan/name "old-style"
                :plan/tasks [{:task/id id-a
                              :task/description "Single task"
                              :task/type :implement}]}
          dag-tasks (dag-orch/plan->dag-tasks plan {})
          task (first dag-tasks)]
      (is (= id-a (:task/id task)))
      (is (nil? (:task/component task)))
      (is (nil? (:task/exclusive-files task))))))

(deftest ^{:stratum 1} task-sub-opts-no-registry-resolves-to-default-test
  (testing "absent :dag/branch-registry on context is treated as an empty
            registry — `:branch` still resolves deterministically.

            Earlier draft kept a 'no-registry → omit :branch' fallback,
            but that fallback reproduced the pre-chaining bug (every
            sub-workflow forks off whatever main is now). There is no
            production caller that hits the no-registry path:
            `execute-dag-loop` always installs one. Failing back to a
            silent 'use whatever default' was a foot-gun, not a feature.

            The new contract: when task-def is supplied, `:branch` is
            ALWAYS set. With no registry and no `:execution/opts :branch`
            on context, the resolver falls back to 'main' — the same
            value `default-spec-branch` produces."
    (let [task-def (make-task-def id-a "A")
          opts (dag-orch/task-sub-opts {} task-def)]
      (is (= "main" (:branch opts))
          "no registry + no spec branch on context → default 'main'"))))

(deftest ^{:stratum 1} task-sub-opts-zero-deps-uses-default-test
  (testing "root task: with registry but no deps, base = default branch.
            The opts SHOULD carry :branch so the sub-workflow's
            acquire-environment is explicit about the fork point — even
            for roots we want to be deterministic, not 'whatever main is
            now'."
    (let [task-def (make-task-def id-a "A")
          ctx (registry-context {} "feat/spec")
          opts (dag-orch/task-sub-opts ctx task-def)]
      (is (= "feat/spec" (:branch opts))
          "zero-dep tasks fork from the spec branch resolved off context"))))

(deftest ^{:stratum 1} task-sub-opts-follows-the-run-create-pr-test
  (let [task-def (make-task-def id-a "A")]
    (testing "a run started without PRs opens none for its tasks"
      (is (false? (task-create-pr {:create-pr? false} task-def))))
    (testing "a run that asks for PRs, or says nothing, opens one per task"
      (is (true? (task-create-pr {:create-pr? true} task-def)))
      (is (true? (task-create-pr {} task-def)))
      (is (true? (:create-pr? (dag-orch/task-sub-opts {} task-def)))))
    (testing "the single arity takes it from the run as well"
      (is (false? (:create-pr? (dag-orch/task-sub-opts {:execution/opts {:create-pr? false}})))))))

(deftest ^{:stratum 1} task-sub-input-threads-pr-provenance-test
  (testing "2-arity threads the parent run id + spec path into the sub-input
            so a DAG task's PR frontmatter maps back to its workflow + spec"
    (let [ctx {:execution/id "parent-run-1"
               :execution/input {:spec/path "work/x.spec.edn"}}
          in  (dag-orch/task-sub-input (make-task-def id-a "A") ctx)]
      (is (= "parent-run-1" (:workflow/parent-id in)))
      (is (= "work/x.spec.edn" (:spec/path in)))
      (is (not (contains? in :workflow/origin-id)) "no lineage recorded, none passed")
      (is (= "first-run" (:workflow/origin-id (dag-orch/task-sub-input
                                               (make-task-def id-a "A")
                                               (assoc ctx :execution/origin-id "first-run"))))
          "the parent's lineage, which outlives its attempt ids")
      (is (= id-a (:task/id in)) "task id distinguishes PRs within the run")))
  (testing "given a spec test command, test deadline and load deadline → each task's input carries them"
    (let [spec-input {:spec/path "work/x.spec.edn"
                      :spec/test-command "bb test:precommit"
                      :spec/test-timeout-ms 900000
                      :spec/load-timeout-ms 5400000}
          ctx {:execution/input spec-input}
          in  (dag-orch/task-sub-input (make-task-def id-a "A") ctx)]
      (is (= "bb test:precommit" (:spec/test-command in)))
      (is (= 900000 (:spec/test-timeout-ms in)))
      (is (= 5400000 (:spec/load-timeout-ms in)))
      (is (not (contains? in :test-command)) "keys the spec lacks stay absent")))
  (testing "1-arity (no context) omits provenance — backward compatible"
    (let [in (dag-orch/task-sub-input (make-task-def id-a "A"))]
      (is (not (contains? in :workflow/parent-id)))
      (is (not (contains? in :spec/path))))))

(deftest ^{:stratum 1} task-sub-opts-single-dep-uses-deps-branch-test
  (testing "single dep registered: base = the dep's persisted branch.
            This is the whole point of the chaining feature — the
            downstream sub-workflow sees its parent's work on disk."
    (let [task-def (make-task-def id-b "B" [id-a])
          ctx (registry-context {id-a {:branch "task-a"}} "main")
          opts (dag-orch/task-sub-opts ctx task-def)]
      (is (= "task-a" (:branch opts))
          "single-dep base resolves to the dep's branch, NOT the spec branch"))))

(deftest ^{:stratum 1} task-sub-opts-release-base-is-parent-pushed-branch-test
  (testing "the release PR base is the dep's PUSHED branch (:pr-branch), so a
            chained task stacks on the parent's PUBLISHED branch — distinct
            from :branch, the LOCAL worktree fork point. Root tasks base on
            the spec branch. (Fixes the #1102 regression where the PR base
            was the unpushed worktree branch task-XXXX.)"
    (let [root  (dag-orch/task-sub-opts (registry-context {} "feat/spec")
                                        (make-task-def id-a "A"))
          child (dag-orch/task-sub-opts
                 (registry-context {id-a {:branch "task-a" :pr-branch "mf/a-pushed"}} "main")
                 (make-task-def id-b "B" [id-a]))]
      (is (= "feat/spec" (:release/base-branch root))
          "root task's PR bases on the spec branch")
      (is (= "task-a" (:branch child))
          "worktree fork point = dep's local branch (unchanged)")
      (is (= "mf/a-pushed" (:release/base-branch child))
          "PR base = dep's PUSHED branch, not the worktree branch")
      (is (not= (:branch child) (:release/base-branch child))
          "PR base differs from the worktree fork — the regression fix")))

  (testing "single dep with no recorded :pr-branch (not yet released) → PR
            base falls back to the spec branch rather than a missing ref"
    (let [child (dag-orch/task-sub-opts
                 (registry-context {id-a {:branch "task-a"}} "main")
                 (make-task-def id-b "B" [id-a]))]
      (is (= "main" (:release/base-branch child)))))

  (testing "a run from a detached checkout (spec branch \"HEAD\") sets NO
            :release/base-branch for a task that falls back to the spec
            branch: \"HEAD\" names no branch, and the release would fetch
            it and open its PR against it. The worktree still forks there."
    (let [root  (dag-orch/task-sub-opts (registry-context {} detached-spec-branch)
                                        (make-task-def id-a "A"))
          child (dag-orch/task-sub-opts
                 (registry-context {id-a {:branch "task-a" :pr-branch "mf/a-pushed"}}
                                   detached-spec-branch)
                 (make-task-def id-b "B" [id-a]))]
      (is (not (contains? root :release/base-branch)))
      (is (= detached-spec-branch (:branch root)) "the worktree fork point is unchanged")
      (is (= "mf/a-pushed" (:release/base-branch child))
          "a chained task still stacks on its parent's pushed branch")))

  (testing "single-arity (task-def nil, adapter / non-DAG path) sets NO
            :release/base-branch — no forced override/fetch in the release
            phase, preserving pre-stacking semantics"
    (let [opts (dag-orch/task-sub-opts (registry-context {} "feat/spec"))]
      (is (not (contains? opts :release/base-branch))))))

(deftest ^{:stratum 1} task-sub-opts-single-dep-unregistered-falls-back-test
  (testing "single dep not yet registered: fall back to default branch.
            Defensive: scheduler shouldn't allow this in practice (deps
            run first) but failing-soft beats blocking when the prior
            task crashed before persisting."
    (let [task-def (make-task-def id-b "B" [id-a])
          ctx (registry-context {} "main")
          opts (dag-orch/task-sub-opts ctx task-def)]
      (is (= "main" (:branch opts))
          "unregistered dep falls back to spec branch — no block"))))

(deftest ^{:stratum 1} task-sub-opts-multi-dep-attempts-merge-test
  (testing "Multi-parent task: v2 invokes merge-parent-branches! instead of
            rejecting at plan time. In a test context whose host repo
            doesn't have these branches, the merge attempt fails fast with
            a typed :anomalies/dag-multi-parent-branch-unresolvable
            anomaly, which task-sub-opts surfaces via :dag/merge-anomaly.
            The sub-workflow MUST NOT run with a stale :branch — opts
            should not silently fall through to a default branch on the
            multi-parent path. (Stage 2 will replace this anomaly path
            with the resolution sub-workflow.)"
    (let [root (isolation/temp-root!)
          task-def (make-task-def id-c "C" [id-a id-b])
          ctx (assoc (registry-context {id-a {:branch "task-a-not-in-test-repo"}
                                        id-b {:branch "task-b-not-in-test-repo"}}
                                       "main")
                     :execution/repo-path root)]
      (try
        (isolation/init-host-repo! root)
        (let [opts (dag-orch/task-sub-opts ctx task-def)]
          (is (not (contains? opts :branch))
              "merge anomaly must not produce a branch — sub-workflow would otherwise
               fork off a stale value")
          (is (some? (:dag/merge-anomaly opts))
              "the anomaly is surfaced for the caller (run-mini-workflow) to
               short-circuit on")
          (is (= :anomalies/dag-multi-parent-branch-unresolvable
                 (get-in opts [:dag/merge-anomaly :anomaly/category]))
              "branch-unresolvable is the right category — branches don't exist in
               the test repo, so rev-parse fails before any merge is attempted"))
        (finally
          (isolation/delete-tree! root))))))

(deftest ^{:stratum 1} task-sub-opts-multi-dep-rejects-invalid-branch-name-test
  (testing "Multi-parent task: a parent whose registered branch starts with '-'
            is rejected before git is invoked, surfacing a typed
            :anomalies/dag-multi-parent-branch-name-invalid anomaly."
    (let [task-def (make-task-def id-c "C" [id-a id-b])
          ctx (registry-context {id-a {:branch "-flag-injection"}
                                 id-b {:branch "task-b"}}
                                "main")
          opts (dag-orch/task-sub-opts ctx task-def)]
      (is (not (contains? opts :branch))
          "invalid branch name must not produce a usable :branch")
      (is (some? (:dag/merge-anomaly opts))
          "anomaly is surfaced for run-mini-workflow to short-circuit on")
      (is (= :anomalies/dag-multi-parent-branch-name-invalid
             (get-in opts [:dag/merge-anomaly :anomaly/category]))
          "leading-dash branch returns branch-name-invalid before any git invocation"))))

(deftest ^{:stratum 1} task-sub-opts-multi-dep-rejects-all-invalid-ref-shapes-test
  ;; Coverage extension after Copilot review on PR #1048: the
  ;; strengthened `valid-ref-name?` rejects more than just leading-dash
  ;; (revision operators, whitespace, ref-format-forbidden sequences,
  ;; empty string). Pin each rejection class so the predicate cannot
  ;; quietly weaken back to letting e.g. `"HEAD~1"` through to
  ;; `git rev-parse`.
  (testing "structurally invalid ref shapes each trigger branch-name-invalid"
    (doseq [[label bad-branch]
            [["empty string"            ""]
             ["leading dash (flag risk)" "-flag-injection"]
             ["whitespace"               "feat branch"]
             ["tilde (revision op)"      "HEAD~1"]
             ["caret (revision op)"      "HEAD^"]
             ["colon (refspec sep)"      "refs/heads:foo"]
             ["question mark glob"       "feat?"]
             ["asterisk glob"            "feat*"]
             ["open bracket"             "feat["]
             ["close bracket"            "feat]"]
             ["backslash"                "feat\\bad"]
             ["double dot range"         "main..feat"]
             ["at-brace reflog syntax"   "main@{1}"]
             ["double slash"             "feat//inner"]]]
      (let [task-def (make-task-def id-c "C" [id-a id-b])
            ctx (registry-context {id-a {:branch bad-branch}
                                   id-b {:branch "task-b"}}
                                  "main")
            opts (dag-orch/task-sub-opts ctx task-def)]
        (is (not (contains? opts :branch))
            (str label ": invalid branch must not produce a usable :branch"))
        (is (= :anomalies/dag-multi-parent-branch-name-invalid
               (get-in opts [:dag/merge-anomaly :anomaly/category]))
            (str label ": surfaces branch-name-invalid before git invocation"))))))

;; v2 multi-parent: forest gate is dropped (informational logging only).
;; Diamond plans run end-to-end via merge-parent-branches!. With no
;; llm-backend in the test context, sub-workflows resolve to placeholder
;; results and don't actually invoke the merge path; the test below pins
;; that the gate is dropped and the run reaches completion. Real merge
;; behavior is exercised by the integration tests.
(deftest ^{:stratum 1} execute-plan-as-dag-accepts-forest-test
  (testing "linear chain is a forest — orchestrator runs to completion"
    (let [[logger entries] (log/collecting-logger)
          plan {:plan/id (random-uuid)
                :plan/name "linear"
                :plan/tasks [(make-plan-task id-a "A")
                             (make-plan-task id-b "B" [id-a])]}
          result (dag-orch/execute-plan-as-dag plan {:logger logger})]
      (is (:success? result) "forest plan should run to success")
      (is (= 2 (:tasks-completed result)))
      (is (not-any? #(= :dag/multi-parent-detected (:log/event %)) @entries)
          "a plan with no fan-in task logs no multi-parent detection"))))

(deftest ^{:stratum 1} execute-plan-as-dag-accepts-diamond-test-v2
  (testing "v2: diamond (multi-parent) plan is no longer rejected at plan
            time. The forest gate is dropped; multi-parent tasks run
            through `merge-parent-branches!`. With placeholder execution
            (no llm-backend) all four tasks complete; the merge code path
            isn't exercised here because placeholder-result short-circuits
            before sub-workflow invocation. Real merge behavior is in
            the integration tests; this test is the unit-level pin that
            v1's plan-time rejection is gone."
    (let [[logger entries] (log/collecting-logger)
          plan {:plan/id (random-uuid)
                :plan/name "diamond"
                :plan/tasks [(make-plan-task id-a "A")
                             (make-plan-task id-b "B" [id-a])
                             (make-plan-task id-c "C" [id-a])
                             (make-plan-task id-d "D" [id-b id-c])]}
          result (dag-orch/execute-plan-as-dag plan {:logger logger})
          detected (first (filter #(= :dag/multi-parent-detected (:log/event %)) @entries))]
      (is (:success? result)
          "v2 runs diamond plans end-to-end")
      (is (= 4 (:tasks-completed result))
          "all four tasks complete (placeholder execution, no real merge)")
      (is (some? detected)
          "the multi-parent detection is logged for plan-quality observability —
           dashboard surfaces fan-in even though it doesn't reject")
      (is (= [id-d] (mapv :task/id (get-in detected [:data :multi-parent-tasks])))
          "the log names the fan-in task"))))

(defn- ^{:stratum 1} approx=
  [expected actual]
  (< (Math/abs (double (- expected actual))) cost-usd-epsilon))

;; Artifact-of-record selection across repair iterations.
;;
;; `:execution/artifacts` accumulates across every phase invocation
;; (state.clj:186 `update :execution/artifacts into ...`). When a task
;; succeeds after one or more review:changes-requested cycles, the
;; vector ends up holding the failing-iteration artifacts AHEAD of
;; the succeeding ones'. `run-mini-workflow` must pick the LAST
;; entry so the `:dag/task-completed` event reports the artifact
;; that actually shipped — not an early failing iteration that was
;; later repaired. Bug observed 2026-05-12 on PR #861.
(deftest ^{:stratum 1} run-mini-workflow-selects-last-artifact-test
  (testing "When :execution/artifacts has multiple entries from repair
            iterations, the wf-result :artifact must be the LAST entry
            (the final iteration's), not the first (an earlier failing
            iteration's). See project_dogfood_findings_2026_05_12.md
            → 'Stale verifier feedback'."
    (let [early-artifact  {:status :success
                           :summary "iter 1 — runner_events.clj modified but core change is absent"}
          middle-artifact {:status :success
                           :summary "iter 2 — still broken"}
          final-artifact  {:status :success
                           :environment-id "task-7bedbf77"
                           :summary "iter 3 — :meta diagnostic block added, tests pass"}
          stub-result     {:execution/status :completed
                           :execution/artifacts [early-artifact middle-artifact final-artifact]
                           :execution/metrics {:tokens 100 :cost-usd 0.05 :duration-ms 1000}
                           :execution/phase-results {}}
          context         {:execution/run-pipeline-fn (fn [_sw _in _opts] stub-result)
                           :execution/workflow {:workflow/pipeline []}
                           :execution/opts {:branch "main"}}
          task-def        (make-task-def id-a "Test multi-iter task")
          wf-result       (dag-orch/run-mini-workflow task-def context)]
      (is (:success? wf-result)
          "phase/succeeded? recognizes :execution/status :completed")
      (is (= final-artifact (:artifact wf-result))
          "artifact-of-record is the LAST entry, not the first — picking
           `(first artifacts)` would surface the iter-1 'core change is absent'
           summary even though iter 3 shipped the fix"))))

(deftest ^{:stratum 1} run-mini-workflow-single-artifact-still-selected-test
  (testing "Single-iteration happy path: with exactly one artifact in the
            vector, `(last artifacts)` selects it just as `(first artifacts)`
            would. Confirms the fix doesn't regress the no-repair case."
    (let [only-artifact {:status :success
                         :summary "shipped first time"}
          stub-result   {:execution/status :completed
                         :execution/artifacts [only-artifact]
                         :execution/metrics {:tokens 50 :cost-usd 0.02 :duration-ms 500}
                         :execution/phase-results {}}
          context       {:execution/run-pipeline-fn (fn [_sw _in _opts] stub-result)
                         :execution/workflow {:workflow/pipeline []}
                         :execution/opts {:branch "main"}}
          task-def      (make-task-def id-a "Happy path task")
          wf-result     (dag-orch/run-mini-workflow task-def context)]
      (is (:success? wf-result))
      (is (= only-artifact (:artifact wf-result))
          "single-artifact case still works"))))

;------------------------------------------------------------------------------ Layer 4.5
;; extract-pr-info-from-result :deps extraction.
;;
;; DAG task-defs (produced by `plan->dag-tasks`) carry validated
;; dependencies under `:task/deps`, not the raw plan-level `:task/dependencies`
;; key. `extract-pr-info-from-result` must read `:task/deps` — reading
;; `:task/dependencies` off a DAG task-def always returns an empty set.
(deftest ^{:stratum 1} extract-pr-info-from-result-reads-task-deps-test
  (testing "pr-info's :deps reflects the task-def's actual :task/deps,
            not the raw plan-level :task/dependencies key (which DAG
            task-defs never carry)"
    (let [deps           [id-a id-b]
          task-def       (make-task-def id-c "Downstream task" deps)
          release-result {:result {:output {:workflow/pr-info {:pr-number 42
                                                               :branch "task-c"}}}}
          result         {:execution/phase-results {:release release-result}}
          pr-info        (dag-orch/extract-pr-info-from-result result task-def)]
      (is (= deps (:deps pr-info))
          "must equal the task-def's :task/deps, not an empty set"))))

(deftest ^{:stratum 1} extract-pr-info-from-result-no-deps-test
  (testing "root task (no deps) yields an empty :deps"
    (let [task-def       (make-task-def id-a "Root task")
          release-result {:result {:output {:workflow/pr-info {:pr-number 1}}}}
          result         {:execution/phase-results {:release release-result}}
          pr-info        (dag-orch/extract-pr-info-from-result result task-def)]
      (is (= [] (:deps pr-info))))))

(deftest ^{:stratum 1} emit-batch-events-emits-task-completed-for-success-test
  (testing ":dag/task-completed fires for every dag/ok? result in batch"
    (let [completed-calls (atom [])
          failed-calls    (atom [])]
      (with-redefs [resilience/emit-dag-task-completed!
                    (fn [_es _wf tid result] (swap! completed-calls conj [tid result]))
                    resilience/emit-dag-task-failed!
                    (fn [_es _wf tid result] (swap! failed-calls conj [tid result]))]
        (let [results {id-a {:ok? true :data {:summary "done a"}}
                       id-b {:ok? true :data {:summary "done b"}}}]
          (dag-orch/emit-batch-events! results ::stream "wf-1")
          (is (= emit-batch-task-count (count @completed-calls)))
          (is (= emit-batch-no-calls (count @failed-calls)))
          (is (= #{id-a id-b} (set (map first @completed-calls)))))))))

(deftest ^{:stratum 1} emit-batch-events-emits-task-failed-for-failures-test
  (testing ":dag/task-failed fires for every dag/err? result in batch"
    (let [completed-calls (atom [])
          failed-calls    (atom [])]
      (with-redefs [resilience/emit-dag-task-completed!
                    (fn [_es _wf tid result] (swap! completed-calls conj [tid result]))
                    resilience/emit-dag-task-failed!
                    (fn [_es _wf tid result] (swap! failed-calls conj [tid result]))]
        (let [results {id-a {:ok? false :error {:code :ci-failed :message "boom a"}}
                       id-b {:ok? false :error {:code :ci-failed :message "boom b"}}}]
          (dag-orch/emit-batch-events! results ::stream "wf-1")
          (is (= emit-batch-no-calls (count @completed-calls)))
          (is (= emit-batch-task-count (count @failed-calls)))
          (is (= #{id-a id-b} (set (map first @failed-calls))))
          (is (= #{"boom a" "boom b"}
                 (set (map #(get-in (second %) [:error :message]) @failed-calls)))))))))

(deftest ^{:stratum 1} emit-batch-events-emits-both-events-for-mixed-batch-test
  (testing "mixed batch produces completed for ok and failed for err.
            Asserts set membership not vector order — results is a hash-map
            and iteration order is not guaranteed across JVM / Clojure
            implementations."
    (let [completed-calls (atom [])
          failed-calls    (atom [])]
      (with-redefs [resilience/emit-dag-task-completed!
                    (fn [_es _wf tid _result] (swap! completed-calls conj tid))
                    resilience/emit-dag-task-failed!
                    (fn [_es _wf tid _result] (swap! failed-calls conj tid))]
        (let [results {id-a {:ok? true :data {:summary "ok"}}
                       id-b {:ok? false :error {:code :timeout :message "fail"}}}]
          (dag-orch/emit-batch-events! results ::stream "wf-1")
          (is (= #{id-a} (set @completed-calls)))
          (is (= #{id-b} (set @failed-calls))))))))

(deftest ^{:stratum 1} task-sub-input-other-plan-tasks-test
  (let [other-tasks [{:task/description "Add the CLI command"}]
        listed (assoc (make-task-def id-a "A") :task/other-plan-tasks other-tasks)
        reviewed-run (dag-run-context false [:implement :verify :review])]
    (testing "given a task with other plan tasks, in a run that reviews its whole change → their summaries reach the sub-workflow's input"
      (is (= other-tasks (:task/other-plan-tasks (dag-orch/task-sub-input listed reviewed-run)))))
    (testing "given a run whose tasks open pull requests → no :task/other-plan-tasks: the run skips its own review"
      (is (not (contains? (dag-orch/task-sub-input listed (dag-run-context true [:implement :verify :review]))
                          :task/other-plan-tasks))))
    (testing "given a workflow with no review phase → no :task/other-plan-tasks"
      (is (not (contains? (dag-orch/task-sub-input listed (dag-run-context false [:implement :verify]))
                          :task/other-plan-tasks))))
    (testing "given a task with none → no :task/other-plan-tasks"
      (is (not (contains? (dag-orch/task-sub-input (make-task-def id-a "A") reviewed-run)
                          :task/other-plan-tasks))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} task-sub-input-files-in-scope-test
  (let [spec-scope ["tasks/*.clj" "bb.edn"]
        spec-ctx   (spec-run-context {:type :refactor :scope spec-scope})]
    (testing "given a task that lists files → its own files, not the spec's"
      (is (= ["tasks/foo.clj"]
             (:files-in-scope (dag-orch/task-sub-input (task-def-with-files ["tasks/foo.clj"])
                                                       spec-ctx)))))
    (testing "given a task that lists no files → the spec's scope, which review requires"
      (is (= spec-scope
             (:files-in-scope (dag-orch/task-sub-input (make-task-def id-a "A") spec-ctx))))
      (is (= spec-scope
             (:files-in-scope (dag-orch/task-sub-input (task-def-with-files []) spec-ctx)))
          "an empty list counts as none"))
    (testing "given no task files and no spec scope → no :files-in-scope"
      (is (not (contains? (dag-orch/task-sub-input (make-task-def id-a "A")
                                                   (spec-run-context {:type :refactor}))
                          :files-in-scope)))
      (is (not (contains? (dag-orch/task-sub-input (make-task-def id-a "A"))
                          :files-in-scope))))))

(deftest ^{:stratum 2} aggregate-results-sums-metrics-from-ok-and-err-test
  (testing "Both dag/ok and dag/err results contribute to the
            aggregate :total-tokens / :total-cost / :total-duration.
            Pre-fix the rollup only inspected `[:data :metrics ...]`
            which silently dropped every failed task — for a dogfood
            run with all tasks failing, total-tokens reported zero
            despite a per-task implementer carrying real token counts.
            With the fix, dag/err's `[:error :data :metrics ...]`
            shape is also picked up so failed tasks contribute to the
            rollup the same way completed ones do."
    (let [{:keys [ok err sum]} aggregate-rollup-fixture
          ok-result  (dag/ok  {:metrics ok})
          err-result (dag/err :task-execution-failed "boom"
                              {:metrics err})
          mixed      {:t-ok ok-result :t-err err-result}
          agg        (dag-orch/aggregate-results mixed)]
      (is (= (:tokens sum) (:total-tokens agg))
          "ok + err token contributions both flow into the rollup")
      (is (approx= (:cost-usd sum) (:total-cost agg))
          ":cost-usd from both results sums correctly via the ok/err-
           aware accessor (within IEEE-double rounding)")
      (is (= (:duration-ms sum) (:total-duration agg))
          ":duration-ms also rolls up from both shapes"))))

(deftest ^{:stratum 2} plan-to-dag-tasks-keeps-declared-dep-order-test
  (testing "given a vector of dependencies → :task/deps keeps the plan's
            declaration order, the order merge hands parents to git"
    (is (= [:zeta :alpha :mid] (:task/deps (fan-in-dag-task [:zeta :alpha :mid]))))
    (is (= [:mid :zeta] (:task/deps (fan-in-dag-task [:mid :zeta :mid])))
        "a repeated dependency keeps its first position")))

(deftest ^{:stratum 2} plan-to-dag-tasks-sorts-set-deps-by-str-test
  (testing "given a set of dependencies → :task/deps is sorted by str of
            each id, since a set has no declaration order (spec §3.1)"
    (is (= [:alpha :mid :zeta] (:task/deps (fan-in-dag-task #{:zeta :alpha :mid})))))
  (testing "given a set of UUID strings in mixed case → sorted by str of the
            UUIDs they name, the ids :task/deps holds"
    (let [a #uuid "a0000000-0000-0000-0000-000000000000"
          b #uuid "b0000000-0000-0000-0000-000000000000"
          plan {:plan/id (random-uuid)
                :plan/tasks [(make-plan-task a "A")
                             (make-plan-task b "B")
                             (make-plan-task :fan-in "Fan-in"
                                             #{(str a) "B0000000-0000-0000-0000-000000000000"})]}]
      (is (= [a b] (:task/deps (last (dag-orch/plan->dag-tasks plan {}))))))))

(deftest ^{:stratum 2} plan-to-dag-tasks-forwards-merge-strategy-test
  (testing "given a multi-parent task with :task/merge-strategy → its DAG
            task carries it, where merge-parent-branches! reads it"
    (let [fan-in (fan-in-dag-task [:zeta :alpha] {:task/merge-strategy :sequential-merge})]
      (is (= [:zeta :alpha] (:task/deps fan-in)))
      (is (= :sequential-merge (:task/merge-strategy fan-in))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.workflow.dag-orchestrator-test)

  :leave-this-here)
