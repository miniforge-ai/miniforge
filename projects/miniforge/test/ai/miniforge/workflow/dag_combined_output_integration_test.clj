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
(ns ai.miniforge.workflow.dag-combined-output-integration-test
  "Which tasks are a DAG's leaves, how their branches merge, and how the
   merge lands in the run's checkout. Each test runs real git in a temp
   repo that is both the host repo and the run's checkout."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.phase.interface.boundary-commit :as boundary-commit]
   [ai.miniforge.release-executor.interface :as release-executor]
   [ai.miniforge.response.interface :as response]
   [ai.miniforge.workflow.context :as ctx]
   [ai.miniforge.workflow.dag-combined-output :as combined]
   [ai.miniforge.workflow.dag-one-task :as one-task]
   [ai.miniforge.workflow.execution-dag :as execution-dag]
   [ai.miniforge.workflow.merge-parent-fixtures :refer [run-git! commit-file! define-hook!]]
   [ai.miniforge.workflow.phase-test-support :as phase-test-support]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing use-fixtures]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:dynamic *repo* nil)

(def ^{:stratum 0} tasks
  "Three tasks: :b builds on :a, :c stands alone. :b and :c are the leaves."
  {:a {:task/id :a}
   :b {:task/id :b :task/deps #{:a}}
   :c {:task/id :c}})

(def ^{:stratum 0} upcasing-textconv
  "A text conversion that upper-cases what it reads. A patch made through it
   carries different bytes from the commits, so the landing refuses a
   repository config that names it."
  "tr a-z A-Z <")

(def ^{:stratum 0} workflow
  {:workflow/id       :test
   :workflow/version  "1.0.0"
   :workflow/pipeline [{:phase phase-test-support/runner-test-plan}
                       {:phase phase-test-support/runner-test-done}]})

(defn ^{:stratum 0} repo-fixture
  "Run F with *repo* bound to a fresh repo on main holding README.md and
   old.txt."
  [f]
  (let [repo (str (fs/create-temp-dir {:prefix "dag-combined-"}))]
    (try
      (run-git! repo "init" "-q" "-b" "main")
      (run-git! repo "config" "user.email" "test@miniforge.ai")
      (run-git! repo "config" "user.name" "miniforge-test")
      (run-git! repo "config" "commit.gpgsign" "false")
      (commit-file! repo "README.md" "initial\n" "init")
      (commit-file! repo "old.txt" "old\n" "old")
      (binding [*repo* repo] (f))
      (finally (fs/delete-tree repo)))))

(deftest ^{:stratum 0} land-combined-passes-through-what-it-cannot-land-test
  (let [merge-failure {:anomaly/category :anomalies/dag-multi-parent-conflict
                       :anomaly/message  "conflict"}
        unavailable   {:combined/status :unavailable :combined/missing [:b]}]
    (is (nil? (combined/land-combined! "/unused" nil)))
    (is (= merge-failure (combined/land-combined! "/unused" merge-failure)))
    (is (= unavailable (combined/land-combined! "/unused" unavailable)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} task-branch!
  "Branch BRANCH off FROM in *repo*, commit EDITS (path → content, nil to
   delete the path) as the work of PHASES, implement unless given, and
   return to main."
  ([branch from edits] (task-branch! branch from edits [:implement]))
  ([branch from edits phases]
   (run-git! *repo* "checkout" "-q" "-b" branch from)
   (doseq [[path content] edits
           :let [message #(boundary-commit/with-phase-trailers (str branch % path) phases)]]
     (if content
       (commit-file! *repo* path content (message " writes "))
       (do (run-git! *repo* "rm" "-q" path)
           (run-git! *repo* "commit" "-q" "-m" (message " removes ")))))
   (run-git! *repo* "checkout" "-q" "main")))

(defn ^{:stratum 1} submodule!
  "Commit a submodule holding lib.txt at vendor/lib in *repo* and return its
   path."
  []
  (let [submodule (str (fs/create-dirs (fs/path *repo* "vendor/lib")))]
    (run-git! submodule "init" "-q")
    (run-git! submodule "config" "user.email" "test@miniforge.ai")
    (run-git! submodule "config" "user.name" "miniforge-test")
    (run-git! submodule "config" "commit.gpgsign" "false")
    (commit-file! submodule "lib.txt" "lib\n" "recorded")
    (run-git! *repo* "config" "submodule.vendor/lib.url" submodule)
    (spit (fs/file *repo* ".gitmodules")
          (str "[submodule \"vendor/lib\"]\n\tpath = vendor/lib\n\turl = " submodule "\n"))
    (run-git! *repo* "add" ".gitmodules" "vendor/lib")
    (run-git! *repo* "commit" "-q" "-m" "add a submodule")
    submodule))

(defn ^{:stratum 1} run-context
  "A DAG context over *repo* whose registry maps task ids to BRANCHES."
  [branches]
  {:execution/repo-path     *repo*
   :execution/worktree-path *repo*
   :workflow-id             (str (random-uuid))
   :dag/branch-registry     (atom (reduce-kv (fn [registry id branch]
                                               (dag/register-branch registry id {:branch branch}))
                                             (dag/create-branch-registry)
                                             branches))})

(defn ^{:stratum 1} repo-file
  "PATH's content in *repo*'s checkout, or nil when it does not exist."
  [path]
  (let [f (fs/file *repo* path)]
    (when (fs/exists? f) (slurp f))))

(defn ^{:stratum 1} succeed-dag
  "apply-dag-success on a run whose checkout is *repo*."
  [dag-result]
  (execution-dag/apply-dag-success
   (assoc (ctx/create-context workflow {:task "Test"} {}) :execution/worktree-path *repo*)
   (merge {:success? true :artifacts []} dag-result)
   nil
   ctx/transition-to-completed
   ctx/transition-to-failed))

(deftest ^{:stratum 1} leaf-task-ids-test
  (testing "completed tasks no other task depends on, in a stable order"
    (is (= [:b :c] (combined/leaf-task-ids tasks #{:c :a :b}))))
  (testing "an id the plan does not have is left out"
    (is (= [:b :c] (combined/leaf-task-ids tasks #{:a :b :c :gone})))))

(deftest ^{:stratum 1} with-combined-output-test
  (let [landing {:dag/combine-output? true}]
    (testing "a failed DAG gets no combined output"
      (is (= {:success? false}
             (combined/with-combined-output {:success? false} landing tasks #{:a :b :c}))))
    (testing "a DAG with no completed task gets none"
      (is (= {:success? true} (combined/with-combined-output {:success? true} landing tasks #{}))))
    (testing "a caller that does not land the output gets none, and no merge runs"
      (is (= {:success? true}
             (combined/with-combined-output {:success? true} {:pre-completed-ids #{:a}}
               tasks #{:a :b :c}))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} combined-output-lands-uncommitted-in-the-checkout-test
  (testing "the leaves' branches merge and every kind of change lands in the run's checkout"
    (task-branch! "task-a" "main" {"src/a.txt" "a\n"})
    (task-branch! "task-b" "task-a" {"README.md" "b\n"})
    (task-branch! "task-c" "main" {"old.txt" nil "src/c.txt" "c\n"})
    (let [head     (:out (run-git! *repo* "rev-parse" "HEAD"))
          output   (combined/combine! (run-context {:a "task-a" :b "task-b" :c "task-c"})
                                      tasks #{:a :b :c})
          landed   (combined/land! *repo* output)]
      (is (= :ready (:combined/status output)))
      (is (= [:b :c] (:combined/leaves output)))
      (is (= ["README.md" "old.txt" "src/a.txt" "src/c.txt"] (:combined/files landed)))
      (is (= "b\n" (repo-file "README.md")) "a leaf's own change")
      (is (= "a\n" (repo-file "src/a.txt")) "a dependency's change, through the leaf built on it")
      (is (= "c\n" (repo-file "src/c.txt")))
      (is (nil? (repo-file "old.txt")) "a deletion")
      (is (= head (:out (run-git! *repo* "rev-parse" "HEAD"))) "nothing is committed"))))

(deftest ^{:stratum 2} changes-that-do-not-apply-leave-the-checkout-as-it-was-test
  (testing "a checkout whose own edit clashes with the tasks' changes gets none of them"
    (task-branch! "task-c" "main" {"README.md" "task\n" "src/c.txt" "c\n"})
    (spit (fs/file *repo* "README.md") "local edit\n")
    (let [output (combined/combine! (run-context {:c "task-c"}) {:c {:task/id :c}} #{:c})
          landed (combined/land! *repo* output)]
      (is (= :ready (:combined/status output)))
      (is (= :conflict (:anomaly/type landed)))
      (is (= "local edit\n" (repo-file "README.md")))
      (is (nil? (repo-file "src/c.txt"))))))

(deftest ^{:stratum 2} earlier-attempt-tasks-make-the-output-unavailable-test
  (testing "tasks that finished in an earlier attempt, so this run has no branch for them, are named"
    (task-branch! "task-c" "main" {"src/c.txt" "c\n"})
    (is (= {:combined/status :unavailable :combined/missing [:a :b]}
           (combined/combine! (assoc (run-context {:c "task-c"}) :pre-completed-ids #{:a :b})
                              tasks #{:a :b :c}))))
  (testing "a leaf that ran in this attempt started without its earlier-attempt dependency's work"
    (task-branch! "task-b" "main" {"README.md" "b\n"})
    (is (= {:combined/status :unavailable :combined/missing [:a]}
           (combined/combine! (assoc (run-context {:b "task-b" :c "task-c"}) :pre-completed-ids #{:a})
                              tasks #{:a :b :c})))))

(deftest ^{:stratum 2} conflicting-leaves-fail-without-a-resolution-test
  (testing "leaves that conflict give the merge's anomaly, and no resolution edit is made"
    (task-branch! "task-b" "main" {"README.md" "b\n"})
    (task-branch! "task-c" "main" {"README.md" "c\n"})
    (let [edits  (atom 0)
          output (combined/combine! (assoc (run-context {:b "task-b" :c "task-c"})
                                           :dag/resolution-overrides
                                           {:agent-edit-fn (fn [& _] (swap! edits inc))})
                                    {:b {:task/id :b} :c {:task/id :c}} #{:b :c})]
      (is (= :anomalies/dag-multi-parent-unresolvable (:anomaly/category output)))
      (is (zero? @edits)))))

(deftest ^{:stratum 2} a-file-changed-and-deleted-fails-without-a-commit-test
  (testing "leaves that conflict without conflict markers give the merge's anomaly, not a commit"
    (task-branch! "task-b" "main" {"old.txt" "b\n"})
    (task-branch! "task-c" "main" {"old.txt" nil})
    (let [output (combined/combine! (run-context {:b "task-b" :c "task-c"})
                                    {:b {:task/id :b} :c {:task/id :c}} #{:b :c})]
      (is (= :anomalies/dag-multi-parent-unresolvable (:anomaly/category output))))))

(deftest ^{:stratum 2} a-submodule-revision-change-leaves-the-checkout-as-it-was-test
  (testing "combined changes that move a submodule's revision do not land, so none of them do, even with config that hides submodule changes from diff"
    (run-git! *repo* "config" "diff.ignoreSubmodules" "all")
    (run-git! *repo* "checkout" "-q" "-b" "task-c" "main")
    (commit-file! *repo* "src/c.txt" "c\n" "task-c writes src/c.txt")
    (run-git! *repo* "update-index" "--add" "--cacheinfo"
              (str "160000," (str/trim (:out (run-git! *repo* "rev-parse" "HEAD"))) ",vendor/lib"))
    (run-git! *repo* "commit" "-q" "-m" "task-c adds a submodule")
    (run-git! *repo* "checkout" "-q" "main")
    (let [output (combined/combine! (run-context {:c "task-c"}) {:c {:task/id :c}} #{:c})
          landed (combined/land! *repo* output)]
      (is (= :ready (:combined/status output)))
      (is (= :unsupported (:anomaly/type landed)))
      (is (= ["vendor/lib"] (get-in landed [:anomaly/data :combined/submodules])))
      (is (nil? (repo-file "src/c.txt"))))))

(deftest ^{:stratum 2} test-a-text-conversion-the-repository-s-config-names-stops-the-landing
  (testing "given a textconv driver in the repository's config → the landing's diff does not run and nothing lands"
    (commit-file! *repo* ".gitattributes" "*.txt diff=upper\n" "attributes")
    (task-branch! "task-c" "main" {"old.txt" "old\nmore\n" "src/new.txt" "new\n"})
    (let [output (combined/combine! (run-context {:c "task-c"}) {:c {:task/id :c}} #{:c})
          _      (run-git! *repo* "config" "diff.upper.textconv" upcasing-textconv)
          landed (combined/land! *repo* output)]
      (is (= :fault (:anomaly/type landed)))
      (is (str/includes? (:anomaly/message landed) "diff.upper.textconv"))
      (is (= "old\n" (repo-file "old.txt")) "a changed file")
      (is (nil? (repo-file "src/new.txt")) "an added file"))))

(deftest ^{:stratum 2} test-a-clean-filter-the-repository-s-config-names-stops-the-landing-before-its-probes
  (testing "given a clean filter in the repository's config and a tracked file git must re-read → the
            landing is refused naming the filter, the filter never runs, and nothing lands"
    (commit-file! *repo* ".gitattributes" "*.txt filter=mark\n" "attributes")
    (task-branch! "task-c" "main" {"src/c.txt" "c\n"})
    (let [output (combined/combine! (run-context {:c "task-c"}) {:c {:task/id :c}} #{:c})
          ran    (fs/file *repo* ".git" "filter-ran")]
      (run-git! *repo* "config" "filter.mark.clean" (str "touch '" ran "'; cat"))
      (fs/set-last-modified-time (fs/file *repo* "old.txt") (java.time.Instant/now))
      (let [landed (combined/land! *repo* output)]
        (is (= :fault (:anomaly/type landed)))
        (is (str/includes? (:anomaly/message landed) "filter.mark.clean"))
        (is (not (fs/exists? ran)) "the filter did not run")
        (is (nil? (repo-file "src/c.txt")))))))

(deftest ^{:stratum 2} a-configured-whitespace-rule-does-not-change-what-lands-test
  (doseq [[rule path] [["fix" "src/b.txt"] ["error" "src/c.txt"]]]
    (testing (str "given config that sets apply.whitespace to " rule " → the committed bytes land")
      (run-git! *repo* "config" "apply.whitespace" rule)
      (task-branch! rule "main" {path "trailing  \n"})
      (let [output (combined/combine! (run-context {:c rule}) {:c {:task/id :c}} #{:c})]
        (is (= [path] (:combined/files (combined/land! *repo* output))))
        (is (= "trailing  \n" (repo-file path)))))))

(deftest ^{:stratum 2} a-configured-fsmonitor-is-not-started-test
  (testing "given config that names an fsmonitor program → the landing does not run it, and marks the one task's work"
    (task-branch! "task-c" "main" {"src/c.txt" "c\n"})
    (let [output  (combined/combine! (run-context {:c "task-c"}) {:c {:task/id :c}} #{:c})
          started (fs/file *repo* ".git" "started")
          program (fs/file *repo* ".git" "monitor.sh")]
      (spit program (str "#!/bin/sh\ntouch '" started "'\nexit 1\n"))
      (.setExecutable program true)
      (run-git! *repo* "config" "core.fsmonitor" (str program))
      (is (= {:combined/files ["src/c.txt"] :combined/one-task? true} (combined/land! *repo* output)))
      (is (not (fs/exists? started))))))

(deftest ^{:stratum 2} test-one-leaf-does-not-land-when-the-config-defines-a-hook
  (testing "given one leaf and a hook the checkout's config defines → the landing's diff does not run, nothing lands, and the hook does not run"
    (task-branch! "task-c" "main" {"src/c.txt" "c\n"})
    (let [marker (str (fs/file *repo* ".git" "hook-ran"))
          output (combined/combine! (run-context {:c "task-c"}) {:c {:task/id :c}} #{:c})
          _      (define-hook! *repo* marker)
          landed (combined/land! *repo* output)]
      (is (= :ready (:combined/status output)))
      (is (= :fault (:anomaly/type landed)))
      (is (str/includes? (:anomaly/message landed) "hook.mark.command"))
      (is (nil? (repo-file "src/c.txt")))
      (is (not (fs/exists? marker))))))

(deftest ^{:stratum 2} leaves-run-without-a-worktree-have-nothing-to-merge-test
  (testing "a leaf that ran in this attempt with no branch is left out of the merge"
    (task-branch! "task-c" "main" {"src/c.txt" "c\n"})
    (let [output (combined/combine! (run-context {:c "task-c"}) tasks #{:a :b :c})]
      (is (= :ready (:combined/status output)))
      (is (= [:c] (:combined/leaves output)))))
  (testing "with no leaf branched there is nothing to land"
    (is (nil? (combined/combine! (run-context {}) tasks #{:a :b :c})))))

(deftest ^{:stratum 2} apply-dag-success-lands-the-combined-output-test
  (testing "the phase after the DAG starts with the tasks' work in the run's checkout"
    (task-branch! "task-c" "main" {"src/c.txt" "c\n"})
    (let [output (combined/combine! (run-context {:c "task-c"}) {:c {:task/id :c}} #{:c})
          result (succeed-dag {:combined-output output})]
      (is (not= :failed (:execution/status result)))
      (is (= "c\n" (repo-file "src/c.txt"))))))

(deftest ^{:stratum 2} apply-dag-success-fails-when-the-output-does-not-land-test
  (testing "the run fails and keeps the DAG's spend and artifacts"
    (task-branch! "task-c" "main" {"README.md" "task\n"})
    (spit (fs/file *repo* "README.md") "local edit\n")
    (let [output (combined/combine! (run-context {:c "task-c"}) {:c {:task/id :c}} #{:c})
          result (succeed-dag {:combined-output output
                               :artifacts       [{:artifact/id :task-artifact}]
                               :metrics         {:tokens 7}})
          error  (first (filter #(= :dag-combined-output-failed (:type %))
                                (:execution/errors result)))]
      (is (= :failed (:execution/status result)))
      (is (str/includes? (:message error) "do not apply"))
      (is (= :anomalies.workflow/dag-combined-output-failed
             (response/last-anomaly (:execution/response-chain result))))
      (is (= 7 (get-in result [:execution/metrics :tokens])))
      (is (some #{{:artifact/id :task-artifact}} (:execution/artifacts result))))))

(deftest ^{:stratum 2} test-apply-dag-success-fails-when-the-config-defines-a-hook
  (testing "given two leaves and a hook the repository's config defines → the run fails with dag-combined-output-failed, the checkout gets none of the work, and the hook does not run"
    (task-branch! "task-b" "main" {"src/b.txt" "b\n"})
    (task-branch! "task-c" "main" {"src/c.txt" "c\n"})
    (let [marker (str (fs/file *repo* ".git" "hook-ran"))
          _      (define-hook! *repo* marker)
          output (combined/combine! (run-context {:b "task-b" :c "task-c"})
                                    {:b {:task/id :b} :c {:task/id :c}} #{:b :c})
          result (succeed-dag {:combined-output output})
          error  (first (filter #(= :dag-combined-output-failed (:type %))
                                (:execution/errors result)))]
      (is (= :failed (:execution/status result)))
      (is (= :config-hooks (get-in error [:anomaly :merge/reason])))
      (is (= [nil nil] [(repo-file "src/b.txt") (repo-file "src/c.txt")]))
      (is (not (fs/exists? marker))))))

(deftest ^{:stratum 2} apply-dag-success-warns-when-the-output-is-unavailable-test
  (testing "a run whose checkout lacks a resumed task's work cannot complete clean"
    (let [result (succeed-dag {:combined-output {:combined/status  :unavailable
                                                 :combined/missing [:b]}})]
      (is (not= :failed (:execution/status result)))
      (is (true? (:execution/completed-with-warnings? result)))
      (is (some #(= :dag-combined-output-unavailable (:type %)) (:execution/errors result))))))

(deftest ^{:stratum 2} one-task-work-is-marked-test
  (testing "given one task branched off the checkout's commit → the run's context says one task holds the work"
    (task-branch! "task-c" "main" {"src/c.txt" "c\n"})
    (let [output (combined/combine! (run-context {:c "task-c"}) {:c {:task/id :c}} #{:c})]
      (is (true? (:execution/dag-one-task? (succeed-dag {:combined-output output})))))))

(deftest ^{:stratum 2} a-chain-of-tasks-is-marked-test
  (testing "given tasks that build on one another → the last one's branch holds all of the work"
    (task-branch! "task-a" "main" {"src/a.txt" "a\n"})
    (task-branch! "task-b" "task-a" {"src/b.txt" "b\n"})
    (let [output (combined/combine! (run-context {:a "task-a" :b "task-b"})
                                    (select-keys tasks [:a :b]) #{:a :b})]
      (is (= {:combined/files ["src/a.txt" "src/b.txt"] :combined/one-task? true}
             (combined/land! *repo* output))))))

(deftest ^{:stratum 2} a-task-that-changed-nothing-is-marked-test
  (testing "given a task branch with no commit of its own → it is still the checkout's tree"
    (run-git! *repo* "branch" "task-c" "main")
    (let [output (combined/combine! (run-context {:c "task-c"}) {:c {:task/id :c}} #{:c})]
      (is (= {:combined/files [] :combined/one-task? true} (combined/land! *repo* output))))))

(deftest ^{:stratum 2} a-second-task-that-changed-nothing-keeps-the-mark-test
  (testing "given two leaves, one with no commit of its own → the other's branch holds all of the work"
    (run-git! *repo* "branch" "task-b" "main")
    (task-branch! "task-c" "main" {"src/c.txt" "c\n"})
    (let [output (combined/combine! (run-context {:b "task-b" :c "task-c"})
                                    {:b {:task/id :b} :c {:task/id :c}} #{:b :c})]
      (is (= [:b :c] (:combined/leaves output)))
      (is (= {:combined/files ["src/c.txt"] :combined/one-task? true} (combined/land! *repo* output))))))

(deftest ^{:stratum 2} two-leaves-are-not-marked-test
  (testing "given two leaves → no task verified them together, and the run's context has no mark"
    (task-branch! "task-b" "main" {"src/b.txt" "b\n"})
    (task-branch! "task-c" "main" {"src/c.txt" "c\n"})
    (let [output (combined/combine! (run-context {:b "task-b" :c "task-c"})
                                    {:b {:task/id :b} :c {:task/id :c}} #{:b :c})
          result (succeed-dag {:combined-output output})]
      (is (= "b\n" (repo-file "src/b.txt")))
      (is (not (contains? result :execution/dag-one-task?))))))

(deftest ^{:stratum 2} a-checkout-ahead-of-the-task-is-not-marked-test
  (testing "given a checkout with a commit the task's branch lacks → the task verified another tree"
    (task-branch! "task-c" "main" {"src/c.txt" "c\n"})
    (commit-file! *repo* "src/newer.txt" "newer\n" "advance main")
    (let [output (combined/combine! (run-context {:c "task-c"}) {:c {:task/id :c}} #{:c})]
      (is (= {:combined/files ["src/c.txt"]} (combined/land! *repo* output))))))

(deftest ^{:stratum 2} a-checkout-with-a-new-file-is-not-marked-test
  (testing "given an untracked file, which git's config hides → the work lands beside it, unmarked"
    (task-branch! "task-c" "main" {"src/c.txt" "c\n"})
    (run-git! *repo* "config" "status.showUntrackedFiles" "no")
    (spit (fs/file *repo* "notes.txt") "mine\n")
    (let [output (combined/combine! (run-context {:c "task-c"}) {:c {:task/id :c}} #{:c})]
      (is (= {:combined/files ["src/c.txt"]} (combined/land! *repo* output)))
      (is (= "mine\n" (repo-file "notes.txt"))))))

(deftest ^{:stratum 2} an-edited-checkout-is-not-marked-test
  (testing "given an edit to a file no task changed → the task verified another tree"
    (task-branch! "task-c" "main" {"src/c.txt" "c\n"})
    (spit (fs/file *repo* "README.md") "local edit\n")
    (let [output (combined/combine! (run-context {:c "task-c"}) {:c {:task/id :c}} #{:c})]
      (is (= {:combined/files ["src/c.txt"]} (combined/land! *repo* output)))
      (is (= "local edit\n" (repo-file "README.md"))))))

(deftest ^{:stratum 2} a-checkout-with-a-moved-submodule-is-not-marked-test
  (testing "given a submodule at another commit, which git's config hides → the work lands, unmarked"
    (let [submodule (submodule!)]
      (task-branch! "task-c" "main" {"src/c.txt" "c\n"})
      (commit-file! submodule "lib.txt" "moved\n" "moved")
      (run-git! *repo* "config" "diff.ignoreSubmodules" "all")
      (let [output (combined/combine! (run-context {:c "task-c"}) {:c {:task/id :c}} #{:c})]
        (is (= {:combined/files ["src/c.txt"]} (combined/land! *repo* output)))))))

(deftest ^{:stratum 2} a-checkout-with-a-hidden-edit-is-not-marked-test
  (let [_      (task-branch! "task-c" "main" {"src/c.txt" "c\n"})
        output (combined/combine! (run-context {:c "task-c"}) {:c {:task/id :c}} #{:c})
        file   "README.md"]
    (doseq [[mark unmark] [["--assume-unchanged" "--no-assume-unchanged"]
                           ["--skip-worktree" "--no-skip-worktree"]]
            :let [content (slurp (fs/file *repo* file))]]
      (testing (str "given an edit to " file " that " mark " keeps out of git status → the work lands, unmarked")
        (run-git! *repo* "update-index" mark file)
        (spit (fs/file *repo* file) "hidden edit\n")
        (is (= {:combined/files ["src/c.txt"]} (combined/land! *repo* output)))
        (spit (fs/file *repo* file) content)
        (run-git! *repo* "update-index" unmark file)
        (fs/delete (fs/file *repo* "src/c.txt"))))
    (testing "given the same checkout with nothing hidden → the work is marked"
      (is (true? (:combined/one-task? (combined/land! *repo* output)))))))

(deftest ^{:stratum 2} a-checkout-with-a-submodule-is-not-marked-test
  (testing "given a submodule whose own config names a clean filter for a
            file whose stat changed → the work lands, unmarked, and the
            filter never runs"
    (let [submodule (submodule!)
          ran       (str (fs/path (fs/parent *repo*) (str (fs/file-name *repo*) "-filter-ran")))]
      (try
        (task-branch! "task-c" "main" {"src/c.txt" "c\n"})
        (run-git! submodule "config" "filter.mark.clean" (str "touch '" ran "'; cat"))
        (spit (fs/file submodule ".git" "info" "attributes") "* filter=mark\n")
        (fs/set-last-modified-time (fs/file submodule "lib.txt") (java.nio.file.attribute.FileTime/fromMillis 0))
        (let [output (combined/combine! (run-context {:c "task-c"}) {:c {:task/id :c}} #{:c})]
          (is (= {:combined/files ["src/c.txt"]} (combined/land! *repo* output)))
          (is (not (fs/exists? ran))))
        (finally (fs/delete-if-exists ran))))))

(deftest ^{:stratum 2} a-checkout-with-a-submodule-not-checked-out-is-not-marked-test
  (testing "given a submodule in the index that is not checked out, its directory
            empty as a clone leaves it → the work lands, unmarked"
    (fs/create-dirs (fs/file *repo* "vendor/other"))
    (run-git! *repo* "update-index" "--add" "--cacheinfo"
              (str "160000," (str/trim (:out (run-git! *repo* "rev-parse" "HEAD"))) ",vendor/other"))
    (run-git! *repo* "commit" "-q" "-m" "record a submodule")
    (task-branch! "task-d" "main" {"src/d.txt" "d\n"})
    (let [output (combined/combine! (run-context {:d "task-d"}) {:d {:task/id :d}} #{:d})]
      (is (= {:combined/files ["src/d.txt"]} (combined/land! *repo* output))))))

(deftest ^{:stratum 2} a-checkout-with-a-changed-mode-is-not-marked-test
  (testing "given a file made executable, which git's config hides → the work lands, unmarked"
    (task-branch! "task-c" "main" {"src/c.txt" "c\n"})
    (run-git! *repo* "config" "core.fileMode" "false")
    (.setExecutable (fs/file *repo* "README.md") true)
    (let [output (combined/combine! (run-context {:c "task-c"}) {:c {:task/id :c}} #{:c})]
      (is (= {:combined/files ["src/c.txt"]} (combined/land! *repo* output))))))

(deftest ^{:stratum 2} a-checkout-with-an-edit-that-keeps-its-stat-is-not-marked-test
  (testing "given core.trustctime=false and an edit that keeps README.md's size and
            modification time, which that config hides from status → the work lands, unmarked"
    (task-branch! "task-c" "main" {"src/c.txt" "c\n"})
    (run-git! *repo* "config" "core.trustctime" "false")
    (let [f     (fs/file *repo* "README.md")
          mtime (- (System/currentTimeMillis) 100000)]
      (.setLastModified f mtime)
      (run-git! *repo* "update-index" "-q" "--refresh")
      (Thread/sleep (- 1001 (mod (System/currentTimeMillis) 1000)))
      (spit f "INITIAL\n")
      (.setLastModified f mtime))
    (let [output (combined/combine! (run-context {:c "task-c"}) {:c {:task/id :c}} #{:c})]
      (is (= {:combined/files ["src/c.txt"]} (combined/land! *repo* output))))))

(deftest ^{:stratum 2} work-committed-after-implement-is-not-marked-test
  (doseq [[branch phases] {"task-formatted" [:format]
                           "task-held"      [:implement :verify]
                           "task-unnamed"   []}]
    (testing (str "given a branch whose last commit holds the work of " phases
                  " → the task's verify may not have seen it, and the work lands unmarked")
      (task-branch! branch "main" {"src/c.txt" "c\n"})
      (task-branch! (str branch "-later") branch {"src/d.txt" "d\n"} phases)
      (let [output (combined/combine! (run-context {:c (str branch "-later")}) {:c {:task/id :c}} #{:c})]
        (is (= {:combined/files ["src/c.txt" "src/d.txt"]} (combined/land! *repo* output)))
        (run! #(fs/delete (fs/file *repo* %)) ["src/c.txt" "src/d.txt"])))))

(deftest ^{:stratum 2} a-git-that-cannot-tell-lands-without-the-mark-test
  (task-branch! "task-c" "main" {"src/c.txt" "c\n"})
  (let [output      (combined/combine! (run-context {:c "task-c"}) {:c {:task/id :c}} #{:c})
        run-bounded release-executor/run-bounded]
    (doseq [command ["status" "ls-files" "for-each-ref" "log"]]
      (testing (str "given a git whose " command " fails → the work lands, unmarked")
        (with-redefs [release-executor/run-bounded (fn [argv opts]
                                                     (cond-> (run-bounded argv opts)
                                                       (some #{command} argv) (assoc :exit 128)))]
          (is (= {:combined/files ["src/c.txt"]} (combined/land! *repo* output))))
        (is (= "c\n" (repo-file "src/c.txt")))
        (fs/delete (fs/file *repo* "src/c.txt"))))))

(deftest ^{:stratum 2} a-replaced-task-commit-is-not-marked-test
  (testing "given a replacement ref for the task's commit, to another commit of implement's
            work → land! lands the replacement's tree, which the task's checks did not see:
            the work lands, unmarked"
    (task-branch! "task-c" "main" {"src/c.txt" "c\n"})
    (task-branch! "task-r" "main" {"src/c.txt" "replaced\n"})
    (run-git! *repo* "replace" (str/trim (:out (run-git! *repo* "rev-parse" "task-c")))
              (str/trim (:out (run-git! *repo* "rev-parse" "task-r"))))
    (let [output (combined/combine! (run-context {:c "task-c"}) {:c {:task/id :c}} #{:c})]
      (is (= {:combined/files ["src/c.txt"]} (combined/land! *repo* output)))
      (is (= "replaced\n" (repo-file "src/c.txt"))))))

(deftest ^{:stratum 2} a-repository-variable-in-the-environment-is-not-marked-test
  (testing "given GIT_NO_REPLACE_OBJECTS in this process's environment, which land!'s git
            inherits and the probes' does not → the work lands, unmarked"
    (task-branch! "task-c" "main" {"src/c.txt" "c\n"})
    (with-redefs [one-task/process-env (constantly (assoc (into {} (System/getenv)) "GIT_NO_REPLACE_OBJECTS" "1"))]
      (let [output (combined/combine! (run-context {:c "task-c"}) {:c {:task/id :c}} #{:c})]
        (is (= {:combined/files ["src/c.txt"]} (combined/land! *repo* output)))))))

(use-fixtures :each
  phase-test-support/with-workflow-phase-test-support
  repo-fixture)
