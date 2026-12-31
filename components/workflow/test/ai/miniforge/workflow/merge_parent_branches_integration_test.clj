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
(ns ai.miniforge.workflow.merge-parent-branches-integration-test
  "Integration tests for the v2 `merge-parent-branches!` orchestrator
   helper. Each test sets up a real git repo in a temp directory, runs
   real `git` commands, and asserts on the resulting refs / anomalies.
   Slow-ish but high-fidelity — these test the actual git behavior the
   spec depends on (ort vs octopus, ancestor collapse, unrelated
   histories, conflict surfacing)."
  (:require
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing use-fixtures]]
   [ai.miniforge.agent.interface :as agent]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.response.interface :as response]
   [ai.miniforge.workflow.dag-orchestrator :as dag-orch]
   [ai.miniforge.workflow.merge-parent-fixtures :refer [run-git! commit-file!]]
   [ai.miniforge.workflow.dag-merge-anomaly :as merge-anomaly]))

;------------------------------------------------------------------------------ Layer 0

;------------------------------------------------------------------------------ Fixture: temp git repo
(def ^{:stratum 0} ^:dynamic *repo* nil)

(def ^{:stratum 0} ^:dynamic *run-id* nil)

(def ^{:stratum 0} ^:private conflict-path
  "File every conflicting parent in a test adds with its own content, so
   merging any two of them stops on an add/add conflict."
  "src/conflict.txt")

(defn- ^{:stratum 0} resolution-content
  "What the mock resolution agent writes for the conflict at `step`, so a
   test can tell which resolution a merged tree holds."
  [step]
  (str "resolved at step " step "\n"))

(def ^{:stratum 0} ^:private three-parent-branches
  "Registry entries for parents :a, :b, :c on branches task-a, task-b, task-c."
  {:a {:branch "task-a"}
   :b {:branch "task-b"}
   :c {:branch "task-c"}})

(def ^{:stratum 0} ^:private sequential-three-parent-task
  "A :sequential-merge task over the parents in `three-parent-branches`."
  {:task/id "task-d"
   :task/deps [:a :b :c]
   :task/merge-strategy :sequential-merge})

(defn- ^{:stratum 0} with-edit-fn [ctx edit-fn]
  (assoc ctx :dag/resolution-overrides {:agent-edit-fn edit-fn}))

(defn- ^{:stratum 0} branch-registry [entries]
  (atom (reduce-kv dag/register-branch (dag/create-branch-registry) entries)))

(defn ^{:stratum 0} temp-repo-fixture [f]
  (let [repo (str (fs/create-temp-dir {:prefix "mpb-test-"}))]
    (try
      (run-git! repo "init" "-b" "main")
      (run-git! repo "config" "user.email" "test@miniforge.ai")
      (run-git! repo "config" "user.name" "miniforge-test")
      ;; Defeat any global signing config (1Password, GPG agents, etc.)
      ;; that would otherwise prompt or fail during commits in this
      ;; ephemeral repo. Mirrors the orchestrator's --no-gpg-sign flag
      ;; per spec §3.1: tests run hermetically regardless of dev-machine
      ;; signing setup.
      (run-git! repo "config" "commit.gpgsign" "false")
      (run-git! repo "config" "tag.gpgsign" "false")
      (commit-file! repo "README.md" "initial\n" "init")
      ;; Scratch paths are run-scoped; identical fixture inputs must not collide.
      (binding [*repo* repo
                *run-id* (str (random-uuid))]
        (f))
      (finally
        (try (fs/delete-tree repo) (catch Throwable _ nil))))))

;------------------------------------------------------------------------------ Layer 1

;------------------------------------------------------------------------------ Helpers
(defn- ^{:stratum 1} ctx-with-registry
  "Build a context map shaped like the orchestrator's runtime context.
   Registers parents in the registry so resolve-multi-parent-base sees
   them, and points host-repo-path at *repo*."
  [parent-entries]
  {:execution/repo-path *repo*
   :execution/worktree-path *repo*
   :workflow-id *run-id*
   :dag/branch-registry (branch-registry parent-entries)})

(defn- ^{:stratum 1} create-parent-branch!
  "Branch off main, commit a file, return to main. Used to set up
   parent branches with disjoint changes."
  [branch-name path content]
  (run-git! *repo* "checkout" "-b" branch-name "main")
  (commit-file! *repo* path content (str "edit on " branch-name))
  (run-git! *repo* "checkout" "main"))

(defn- ^{:stratum 1} tree-paths [commit-sha]
  (-> (run-git! *repo* "ls-tree" "-r" "--name-only" commit-sha)
      :out
      str/trim
      str/split-lines
      set))

(defn- ^{:stratum 1} file-at [commit-sha path]
  (:out (run-git! *repo* "show" (str commit-sha ":" path))))

(defn- ^{:stratum 1} parent-count [commit-sha]
  (-> (run-git! *repo* "rev-list" "--parents" "-n" "1" commit-sha)
      :out
      str/trim
      (str/split #"\s+")
      count
      dec))

(def ^{:stratum 1} ^:private default-three-parent-task
  "The same task with no merge strategy, so it takes the default :git-merge."
  (dissoc sequential-three-parent-task :task/merge-strategy))

(defn- ^{:stratum 1} step-resolving-edit-fn
  "Mock agent-edit-fn that resolves the conflict on `conflict-path` with
   `resolution-content` for the conflicting step and stages it, as the
   real agent leaves its edits. With `resolve-step?`, a conflict at a step
   it rejects is left as it is, as the no-op stub agent leaves it.
   Records each conflict input in `seen`."
  ([seen] (step-resolving-edit-fn seen (constantly true)))
  ([seen resolve-step?]
   (fn [worktree conflict _iteration]
     (swap! seen conj conflict)
     (if (resolve-step? (:merge/step conflict))
       (do (spit (str worktree "/" conflict-path) (resolution-content (:merge/step conflict)))
           (run-git! worktree "add" conflict-path)
           {:edits/applied 1})
       {:edits/applied 0}))))

;------------------------------------------------------------------------------ Layer 2

;------------------------------------------------------------------------------ Tests: branch unresolvable
(deftest ^{:stratum 2} unregistered-branch-falls-back-to-default-test
  (testing "When no parents are registered (orchestrator state shouldn't
            allow this in production but defensive code is correct
            anyway), merge-parent-branches! falls back to the spec
            default branch."
    (let [task-def {:task/id "task-c" :task/deps [:a :b]}
          ;; Empty registry context
          ctx (assoc (ctx-with-registry {}) :execution/opts {:branch "main"})
          result (dag-orch/merge-parent-branches! ctx task-def)
          data (:data result)]
      (is (dag/ok? result))
      (is (:single-parent? data))
      (is (= :no-registered-parents (:fallback-reason data))))))

;------------------------------------------------------------------------------ Tests: 2-parent happy path
(deftest ^{:stratum 2} independent-fixtures-have-distinct-merge-scratch-paths-test
  (let [first-id (:workflow-id (ctx-with-registry {}))
        other-id (atom nil)
        scratch-path #(merge-anomaly/temp-merge-worktree-path % "same-task" "same-input")]
    (temp-repo-fixture #(reset! other-id (:workflow-id (ctx-with-registry {}))))
    (is (uuid? (parse-uuid first-id)))
    (is (uuid? (parse-uuid @other-id)))
    (is (not= (scratch-path first-id) (scratch-path @other-id)))
    (is (= first-id (:workflow-id (ctx-with-registry {})))
        "replays within one fixture retain the same run identity")))

(deftest ^{:stratum 2} two-parent-disjoint-files-happy-path-test
  (testing "Two parents touching disjoint files merge cleanly via -s ort.
            The result is a real merge commit; the namespaced ref points
            at it; the orchestrator returns dag/ok wrapping {:branch
            :commit-sha ...}."
    (create-parent-branch! "task-a" "src/a.txt" "from a\n")
    (create-parent-branch! "task-b" "src/b.txt" "from b\n")
    (let [task-id "task-c"
          task-def {:task/id task-id
                    :task/deps [:a :b]}
          ctx (ctx-with-registry {:a {:branch "task-a"}
                                  :b {:branch "task-b"}})
          result (dag-orch/merge-parent-branches! ctx task-def)
          data (:data result)]
      (is (dag/ok? result))
      (is (str/starts-with? (:branch data) (str "refs/miniforge/dag-base/" *run-id* "/")))
      (is (string? (:commit-sha data)))
      (is (= 40 (count (:commit-sha data)))
          "commit SHA is full 40-char hex (rev-parse default)")
      ;; The merge commit should have two parents
      (let [parents-cmd (run-git! *repo* "rev-list" "--parents" "-n" "1"
                                  (:commit-sha data))
            parts (str/split (str/trim (:out parents-cmd)) #"\s+")]
        (is (= 3 (count parts))
            "merge commit + 2 parents = 3 SHAs"))
      ;; Both files should be present in the merged tree
      (let [tree (run-git! *repo* "ls-tree" "-r" "--name-only"
                           (:commit-sha data))
            files (set (str/split-lines (str/trim (:out tree))))]
        (is (contains? files "src/a.txt"))
        (is (contains? files "src/b.txt"))))))

;------------------------------------------------------------------------------ Tests: ancestor collapse
(deftest ^{:stratum 2} ancestor-collapses-to-single-parent-test
  (testing "When parent A is an ancestor of parent B, A's contributions
            are already in B. The collapse algorithm drops A and
            returns single-parent fast path against B — no merge commit
            needed, the existing branch is the right base."
    ;; task-a is an ancestor of task-b (b is built on top of a)
    (run-git! *repo* "checkout" "-b" "task-a" "main")
    (commit-file! *repo* "src/a.txt" "from a\n" "edit on a")
    (run-git! *repo* "checkout" "-b" "task-b" "task-a")
    (commit-file! *repo* "src/b.txt" "from b\n" "edit on b")
    (run-git! *repo* "checkout" "main")
    (let [task-def {:task/id "task-c" :task/deps [:a :b]}
          ctx (ctx-with-registry {:a {:branch "task-a"}
                                  :b {:branch "task-b"}})
          result (dag-orch/merge-parent-branches! ctx task-def)
          data (:data result)]
      (is (dag/ok? result))
      (is (:single-parent? data)
          "after ancestor collapse, only task-b remains as effective parent")
      (is (= "task-b" (:branch data))
          "the surviving parent's branch is returned directly")
      (is (some #(= :a (:dropped %)) (:collapsed data))
          ":collapsed records what was absorbed")
      (is (some #(= :b (:absorbed-into %)) (:collapsed data))
          "and which surviving parent absorbed it"))))

;------------------------------------------------------------------------------ Tests: duplicate parent tips
(deftest ^{:stratum 2} duplicate-tips-collapse-test
  (testing "When two declared parents resolve to the same SHA (e.g.
            both branches advanced to the same commit), the duplicate
            collapses and the merge becomes single-parent."
    (run-git! *repo* "checkout" "-b" "task-a" "main")
    (commit-file! *repo* "src/x.txt" "shared\n" "shared edit")
    ;; task-a-alias points at exactly the same commit as task-a
    (run-git! *repo* "branch" "task-a-alias" "task-a")
    (run-git! *repo* "checkout" "main")
    (let [task-def {:task/id "task-c" :task/deps [:a :alias]}
          ctx (ctx-with-registry {:a     {:branch "task-a"}
                                  :alias {:branch "task-a-alias"}})
          result (dag-orch/merge-parent-branches! ctx task-def)]
      (is (dag/ok? result))
      (is (:single-parent? (:data result))
          "duplicate tips collapse to one effective parent"))))

;------------------------------------------------------------------------------ Tests: unrelated histories
(deftest ^{:stratum 2} unrelated-histories-anomaly-test
  (testing "When parents share no common ancestor (e.g. one came from a
            separate `git init`), v2 surfaces a typed anomaly rather than
            using `--allow-unrelated-histories`. This protects against
            accidental cross-repo / stray-init situations."
    (create-parent-branch! "task-a" "src/a.txt" "from a\n")
    ;; Build task-b on a synthetic root commit unrelated to main
    (run-git! *repo* "checkout" "--orphan" "task-b")
    (run-git! *repo* "rm" "-rf" ".")
    (commit-file! *repo* "src/b.txt" "from b — unrelated\n" "unrelated root")
    (run-git! *repo* "checkout" "main")
    (let [task-def {:task/id "task-c" :task/deps [:a :b]}
          ctx (ctx-with-registry {:a {:branch "task-a"}
                                  :b {:branch "task-b"}})
          result (dag-orch/merge-parent-branches! ctx task-def)]
      (is (= :anomalies/dag-multi-parent-unrelated-histories
             (:anomaly/category result))))))

;------------------------------------------------------------------------------ Tests: conflict
(deftest ^{:stratum 2} conflict-surfaces-unresolvable-via-resolution-loop-test
  (testing "When two parents touch the same file with different content,
            the merge conflicts and Stage 2B routes to the resolution
            sub-workflow. With the default no-op stub agent (Stage 2C
            will replace it with a real LLM-driven implementer), the
            curator detects recurring-conflict on the second iteration
            and the loop terminates as :dag-multi-parent-unresolvable.
            Stage 1B's :dag-multi-parent-conflict terminal is now an
            internal step inside the resolution loop, not a public
            return value."
    (run-git! *repo* "checkout" "-b" "task-a" "main")
    (commit-file! *repo* "src/conflict.txt" "from a\n" "a edit")
    (run-git! *repo* "checkout" "-b" "task-b" "main")
    (commit-file! *repo* "src/conflict.txt" "from b\n" "b edit")
    (run-git! *repo* "checkout" "main")
    (let [task-def {:task/id "task-c" :task/deps [:a :b]}
          ctx (ctx-with-registry {:a {:branch "task-a"}
                                  :b {:branch "task-b"}})
          result (dag-orch/merge-parent-branches! ctx task-def)]
      (is (= :anomalies/dag-multi-parent-unresolvable
             (:anomaly/category result)))
      (is (= :curator/recurring-conflict (:resolution/reason result))
          "no-op stub agent → curator finds the same conflict path on
           iteration 2 → recurring-conflict early-out per spec §6.1.2"))))

(deftest ^{:stratum 2} conflict-resolves-end-to-end-via-injected-agent-test
  (testing "Full end-to-end success path through merge-parent-branches!:
            a conflicted merge whose resolution-overrides inject a mock
            agent that resolves the markers should write the resolution
            commit to the namespaced ref and return dag/ok with
            :resolved? true and :resolution-iterations populated. This
            is the success contract Stage 2C's real LLM agent will hit;
            until then, this test pins that the wiring works end-to-end
            with a mock."
    (run-git! *repo* "checkout" "-b" "task-a" "main")
    (commit-file! *repo* "src/conflict.txt" "from a\n" "a edit")
    (run-git! *repo* "checkout" "-b" "task-b" "main")
    (commit-file! *repo* "src/conflict.txt" "from b\n" "b edit")
    (run-git! *repo* "checkout" "main")
    (let [task-def {:task/id "task-c" :task/deps [:a :b]}
          mock-edit (fn [worktree _conflict _iteration]
                      ;; Mock resolves the conflict by overwriting the
                      ;; file with a clean merged version. A real LLM
                      ;; agent would pick the actual content.
                      (spit (str worktree "/src/conflict.txt")
                            "from a\nfrom b\n")
                      ;; Stage the fix so the resolution commit picks it up.
                      (run-git! worktree "add" "src/conflict.txt")
                      {:edits/applied 1})
          ctx (-> (ctx-with-registry {:a {:branch "task-a"}
                                      :b {:branch "task-b"}})
                  (assoc :dag/resolution-overrides
                         {:agent-edit-fn mock-edit}))
          result (dag-orch/merge-parent-branches! ctx task-def)
          data (:data result)]
      (is (dag/ok? result)
          "successful resolution returns dag/ok, not an anomaly")
      (is (true? (:resolved? data))
          ":resolved? observability flag set when success came via the
           resolution loop (vs. direct merge)")
      (is (pos-int? (:resolution-iterations data))
          ":resolution-iterations carries through to the final result")
      (is (str/starts-with? (:branch data) "refs/miniforge/dag-base/")
          "the namespaced ref still names the merge base — downstream
           tasks fork off this ref the same way they would for a
           conflict-free merge")
      (is (string? (:commit-sha data))
          "the resolution commit's SHA is the new merge base"))))

(deftest ^{:stratum 2} auto-default-llm-backend-routes-through-agent-driven-edit-fn-test
  (testing "Stage 2C wiring: when context has :llm-backend and no
            explicit :dag/resolution-overrides, the orchestrator's
            derive-resolution-overrides helper auto-builds an
            agent-driven-edit-fn that delegates to the implementer
            agent. We mock agent/create-implementer + agent/invoke
            here so the test doesn't need a real LLM backend; the
            mock invoke writes the resolution as the real implementer
            would (via tool calls). End-to-end success proves the
            wiring fans out correctly: context :llm-backend ⇒
            agent-driven-edit-fn ⇒ agent/invoke ⇒ resolution commit."
    (run-git! *repo* "checkout" "-b" "task-a" "main")
    (commit-file! *repo* "src/conflict.txt" "from a\n" "a edit")
    (run-git! *repo* "checkout" "-b" "task-b" "main")
    (commit-file! *repo* "src/conflict.txt" "from b\n" "b edit")
    (run-git! *repo* "checkout" "main")
    (let [task-def {:task/id "task-c" :task/deps [:a :b]}
          invoked? (atom false)
          mock-invoke (fn [_agent task ctx]
                        (when-not @invoked?
                          (reset! invoked? true)
                          (let [wt (:execution/worktree-path ctx)]
                            (spit (str wt "/src/conflict.txt")
                                  "from a\nfrom b\n")
                            ;; run-git! throws on non-zero exit; using
                            ;; shell/sh would silently swallow setup
                            ;; failures and surface as an opaque
                            ;; "agent didn't resolve" downstream.
                            (run-git! wt "add" "src/conflict.txt")))
                        (response/success {:edits/applied 1
                                           :task/type (:task/type task)}
                                          nil))]
      (with-redefs [agent/create-implementer (fn [& _] ::mock-impl)
                    agent/invoke mock-invoke]
        (let [ctx (-> (ctx-with-registry {:a {:branch "task-a"}
                                          :b {:branch "task-b"}})
                      (assoc :llm-backend ::mock-backend))
              result (dag-orch/merge-parent-branches! ctx task-def)]
          (is (dag/ok? result)
              "auto-default agent-driven-edit-fn resolved the conflict")
          (is (true? @invoked?)
              "agent/invoke was called via the auto-default closure")
          (is (true? (:resolved? (:data result))))
          (is (pos-int? (:resolution-iterations (:data result)))))))))

(deftest ^{:stratum 2} registered-branch-not-in-repo-anomaly-test
  (testing "When a registered branch doesn't exist in the host repo
            (the registry is out of sync with reality), v2 surfaces a
            typed branch-unresolvable anomaly instead of crashing."
    (let [task-def {:task/id "task-c" :task/deps [:a :b]}
          ctx (ctx-with-registry {:a {:branch "task-a-does-not-exist"}
                                  :b {:branch "task-b-does-not-exist"}})
          result (dag-orch/merge-parent-branches! ctx task-def)]
      (is (= :anomalies/dag-multi-parent-branch-unresolvable
             (:anomaly/category result))))))

;------------------------------------------------------------------------------ Tests: idempotency cache
(deftest ^{:stratum 2} idempotency-second-call-reuses-merge-ref-test
  (testing "Spec §7.2 idempotency: a second call to merge-parent-branches!
            with the same effective inputs reuses the existing namespaced
            ref instead of producing a fresh merge commit. Without the
            cache check, merge commit timestamps would differ on every
            call — same tree, different SHA — defeating the spec's
            'replays of the same effective input reuse the same ref'
            guarantee."
    (create-parent-branch! "task-a" "src/a.txt" "from a\n")
    (create-parent-branch! "task-b" "src/b.txt" "from b\n")
    (let [task-def {:task/id "task-c" :task/deps [:a :b]}
          ctx (ctx-with-registry {:a {:branch "task-a"}
                                  :b {:branch "task-b"}})
          first-result  (dag-orch/merge-parent-branches! ctx task-def)
          second-result (dag-orch/merge-parent-branches! ctx task-def)
          first-data    (:data first-result)
          second-data   (:data second-result)]
      (is (dag/ok? first-result))
      (is (dag/ok? second-result))
      (is (= (:branch first-data) (:branch second-data))
          "same ref name (input-key is deterministic)")
      (is (= (:commit-sha first-data) (:commit-sha second-data))
          "same commit SHA — second call hit the cache, did NOT produce a
           fresh merge commit. This is the property that justifies the
           input-key derivation in spec §3.2 step 6.")
      (is (true? (:cache-hit? second-data))
          "cache-hit flag exposed for observability — dashboard can show
           how often replays are reusing existing merge work")
      (is (false? (:cache-hit? first-data))
          "first call sets up the cache; cache-hit? is false there"))))

;------------------------------------------------------------------------------ Tests: unsupported strategy
(deftest ^{:stratum 2} unsupported-strategy-anomaly-test
  (testing "Strategies not in supported-merge-strategies fail fast with
            a typed anomaly. As of Stage 4a, :git-merge and
            :sequential-merge are supported; any OTHER value still
            surfaces :anomalies/dag-multi-parent-strategy-unsupported."
    (create-parent-branch! "task-a" "src/a.txt" "from a\n")
    (create-parent-branch! "task-b" "src/b.txt" "from b\n")
    (let [task-def {:task/id "task-c"
                    :task/deps [:a :b]
                    ;; Bogus strategy keyword — never supported.
                    :task/merge-strategy :pile-on-merge}
          ctx (ctx-with-registry {:a {:branch "task-a"}
                                  :b {:branch "task-b"}})
          result (dag-orch/merge-parent-branches! ctx task-def)]
      (is (= :anomalies/dag-multi-parent-strategy-unsupported
             (:anomaly/category result)))
      (is (= :pile-on-merge (:merge/strategy result))
          "the requested strategy is echoed back in the anomaly so the
           operator/dashboard knows what was rejected")
      (is (contains? (:merge/supported result) :git-merge)
          "the anomaly carries the supported-strategies set")
      (is (contains? (:merge/supported result) :sequential-merge)
          ":sequential-merge is now in the supported set"))))

;------------------------------------------------------------------------------ Tests: :sequential-merge
(deftest ^{:stratum 2} sequential-merge-three-parent-disjoint-test
  (testing "Three parents touching disjoint files merge cleanly via the
            :sequential-merge strategy: TWO pairwise `ort` merges
            (N parents → N-1 merge invocations), each one a two-parent
            merge against the running result, in plan-declaration order.
            Final HEAD is a chain of two merge commits (p1 merged into
            p0-base, then p2 merged into the result), each with two
            parents. All three files end up in the tree."
    (create-parent-branch! "task-a" "src/a.txt" "from a\n")
    (create-parent-branch! "task-b" "src/b.txt" "from b\n")
    (create-parent-branch! "task-c" "src/c.txt" "from c\n")
    (let [task-def {:task/id "task-d"
                    :task/deps [:a :b :c]
                    :task/merge-strategy :sequential-merge}
          ctx (ctx-with-registry {:a {:branch "task-a"}
                                  :b {:branch "task-b"}
                                  :c {:branch "task-c"}})
          result (dag-orch/merge-parent-branches! ctx task-def)
          data (:data result)]
      (is (dag/ok? result))
      (is (= :sequential-merge (:strategy data)))
      (is (str/starts-with? (:branch data) "refs/miniforge/dag-base/"))
      (is (= 40 (count (:commit-sha data))))
      (let [tree (run-git! *repo* "ls-tree" "-r" "--name-only" (:commit-sha data))
            files (set (str/split-lines (str/trim (:out tree))))]
        (is (contains? files "src/a.txt"))
        (is (contains? files "src/b.txt"))
        (is (contains? files "src/c.txt")))
      ;; Final HEAD has two parents (the sequential-step before it +
      ;; the last parent merged in). The previous step's commit has two
      ;; parents too. Walking back two steps gets us to the original
      ;; checked-out p0 SHA, single-parent root.
      (let [parents-cmd (run-git! *repo* "rev-list" "--parents" "-n" "1"
                                  (:commit-sha data))
            parts (str/split (str/trim (:out parents-cmd)) #"\s+")]
        (is (= 3 (count parts))
            "final merge commit + 2 parents (sequential always 2-parent steps)")))))

(deftest ^{:stratum 2} sequential-merge-conflict-on-the-merge-step-test
  (testing "Two parents conflicting on the same file produce a conflict
            on the (single, since N=2 → N-1=1) merge step. The
            unresolvable anomaly's :merge/strategy preserves
            :sequential-merge so resolution-loop telemetry shows what
            was attempted."
    (run-git! *repo* "checkout" "-b" "task-a" "main")
    (commit-file! *repo* "src/conflict.txt" "from a\n" "a edit")
    (run-git! *repo* "checkout" "-b" "task-b" "main")
    (commit-file! *repo* "src/conflict.txt" "from b\n" "b edit")
    (run-git! *repo* "checkout" "main")
    (let [task-def {:task/id "task-c"
                    :task/deps [:a :b]
                    :task/merge-strategy :sequential-merge}
          ctx (ctx-with-registry {:a {:branch "task-a"}
                                  :b {:branch "task-b"}})
          result (dag-orch/merge-parent-branches! ctx task-def)]
      ;; With the no-op stub agent (Stage 2B's default), the resolution
      ;; loop hits recurring-conflict and terminates as unresolvable.
      ;; The :merge/strategy on the underlying conflict-anomaly carries
      ;; through into the unresolvable anomaly's :merge/strategy too.
      (is (= :anomalies/dag-multi-parent-unresolvable
             (:anomaly/category result)))
      (is (= :sequential-merge (:merge/strategy result))
          "strategy keyword preserved through resolution loop terminal"))))

(deftest ^{:stratum 2} sequential-merge-resumes-after-a-resolved-conflict-test
  (testing "given a :sequential-merge whose first step conflicts and is
            resolved → the parents after that step still merge, so the
            published base carries the third parent's file"
    (create-parent-branch! "task-a" conflict-path "from a\n")
    (create-parent-branch! "task-b" conflict-path "from b\n")
    (create-parent-branch! "task-c" "src/c.txt" "from c\n")
    (let [seen (atom [])
          ctx (with-edit-fn (ctx-with-registry three-parent-branches) (step-resolving-edit-fn seen))
          result (dag-orch/merge-parent-branches! ctx sequential-three-parent-task)
          commit-sha (get-in result [:data :commit-sha])]
      (is (dag/ok? result))
      (is (true? (get-in result [:data :resolved?])))
      (is (= [1] (map :merge/step @seen))
          "only the first step conflicted")
      (is (contains? (tree-paths commit-sha) "src/c.txt")
          "the parent after the resolved step is in the base")
      (is (= (resolution-content 1) (file-at commit-sha conflict-path))
          "the resolution survives the later merge step"))))

(deftest ^{:stratum 2} sequential-merge-resolves-each-conflicting-step-test
  (testing "given a :sequential-merge where every step conflicts → each
            conflict is resolved in turn and the base holds the last one"
    (create-parent-branch! "task-a" conflict-path "from a\n")
    (create-parent-branch! "task-b" conflict-path "from b\n")
    (create-parent-branch! "task-c" conflict-path "from c\n")
    (let [seen (atom [])
          ctx (with-edit-fn (ctx-with-registry three-parent-branches) (step-resolving-edit-fn seen))
          result (dag-orch/merge-parent-branches! ctx sequential-three-parent-task)
          commit-sha (get-in result [:data :commit-sha])]
      (is (dag/ok? result))
      (is (= [1 2] (map :merge/step @seen))
          "step 2 conflicted against step 1's resolution and was resolved")
      (is (= 2 (get-in result [:data :resolution-iterations]))
          "iterations sum over both resolutions")
      (is (= (resolution-content 2) (file-at commit-sha conflict-path))))))

(deftest ^{:stratum 2} sequential-merge-fails-on-a-later-unresolvable-conflict-test
  (testing "given a :sequential-merge whose step 1 conflict is resolved and
            whose step 2 conflict is not → the unresolvable anomaly is
            returned and no base ref is written for step 1's resolution"
    (create-parent-branch! "task-a" conflict-path "from a\n")
    (create-parent-branch! "task-b" conflict-path "from b\n")
    (create-parent-branch! "task-c" conflict-path "from c\n")
    (let [seen (atom [])
          ctx (with-edit-fn (ctx-with-registry three-parent-branches)
                (step-resolving-edit-fn seen #{1}))
          result (dag-orch/merge-parent-branches! ctx sequential-three-parent-task)]
      (is (= :anomalies/dag-multi-parent-unresolvable (:anomaly/category result)))
      (is (= #{1 2} (set (map :merge/step @seen)))
          "step 1 was resolved before step 2 conflicted")
      (is (str/blank? (:out (run-git! *repo* "for-each-ref" "refs/miniforge/dag-base/")))
          "no namespaced base ref"))))

;------------------------------------------------------------------------------ Tests: :git-merge over 3+ parents
(deftest ^{:stratum 2} git-merge-three-disjoint-parents-is-one-octopus-commit-test
  (testing "given three parents touching disjoint files under the default
            strategy → one octopus merge commit with all three as parents"
    (create-parent-branch! "task-a" "src/a.txt" "from a\n")
    (create-parent-branch! "task-b" "src/b.txt" "from b\n")
    (create-parent-branch! "task-c" "src/c.txt" "from c\n")
    (let [result (dag-orch/merge-parent-branches! (ctx-with-registry three-parent-branches)
                                                  default-three-parent-task)]
      (is (dag/ok? result))
      (is (= 3 (parent-count (get-in result [:data :commit-sha])))))))

(deftest ^{:stratum 2} git-merge-octopus-refusal-chains-two-parent-merges-test
  (testing "given three parents where two add the same file under the
            default strategy → octopus refuses without conflict markers, the
            parents merge as chained two-parent steps, and the step that
            conflicts is resolved"
    (create-parent-branch! "task-a" conflict-path "from a\n")
    (create-parent-branch! "task-b" conflict-path "from b\n")
    (create-parent-branch! "task-c" "src/c.txt" "from c\n")
    (let [seen (atom [])
          ctx (with-edit-fn (ctx-with-registry three-parent-branches) (step-resolving-edit-fn seen))
          result (dag-orch/merge-parent-branches! ctx default-three-parent-task)
          commit-sha (get-in result [:data :commit-sha])]
      (is (dag/ok? result) (pr-str result))
      (is (= :git-merge (get-in result [:data :strategy])))
      (is (= [1] (map :merge/step @seen))
          "the conflict stopped at the step that merged task-b")
      (is (= 2 (parent-count commit-sha))
          "the base is the last two-parent step, not an octopus commit")
      (is (contains? (tree-paths commit-sha) "src/c.txt"))
      (is (= (resolution-content 1) (file-at commit-sha conflict-path))))))

(use-fixtures :each temp-repo-fixture)

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.workflow.merge-parent-branches-integration-test)

  :leave-this-here)
