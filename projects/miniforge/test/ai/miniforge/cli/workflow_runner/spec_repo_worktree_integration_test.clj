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
(ns ai.miniforge.cli.workflow-runner.spec-repo-worktree-integration-test
  "Integration test (real git and filesystem): a spec in another repository
   than the working directory's gets its worktrees and task branches from the
   spec's repository, for the run itself and for each task of its plan. Real
   CLI context, runner and worktree executor; `redirect-dot` keeps the
   process's own checkout from being written to."
  (:require
   [ai.miniforge.automation-edge-correlator.interface :as correlator]
   [ai.miniforge.cli.workflow-runner :as sut]
   [ai.miniforge.cli.workflow-runner.context :as context]
   [ai.miniforge.cli.workflow-runner.control :as control]
   [ai.miniforge.cli.workflow-runner.dashboard :as dashboard]
   [ai.miniforge.cli.workflow-runner.display :as display]
   [ai.miniforge.cli.workflow-runner.execution :as execution]
   [ai.miniforge.cli.workflow-runner.execution-mode :as execution-mode]
   [ai.miniforge.cli.workflow-runner.gc-hooks :as gc-hooks]
   [ai.miniforge.cli.workflow-runner.preflight :as preflight]
   [ai.miniforge.cli.workflow-runner.provenance :as provenance]
   [ai.miniforge.cli.workflow-runner.sandbox :as sandbox]
   [ai.miniforge.cli.workflow-runner.setup :as setup]
   [ai.miniforge.cli.workflow-runner.spec-kanban :as spec-kanban]
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.event-stream.interface :as es]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.phase.interface :as phase]
   [ai.miniforge.supervisory-state.interface :as supervisory]
   [ai.miniforge.workflow.isolation-support :as isolation]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} probe-phase :spec-repo-worktree-probe)

(def ^{:stratum 0} probe-budget
  "The smallest budget a phase accepts; the probe phase makes no LLM call."
  {:tokens 1 :iterations 1 :time-seconds 1})

(def ^{:stratum 0} spec-file
  "Path of the spec file inside its repository. A subdirectory, so the
   spec's source dir differs from the repository root it resolves to."
  "work/spec.edn")

(def ^{:stratum 0} task-branch-prefix
  "Prefix of the branch the worktree executor creates for a task worktree
   (`task-<first 8 chars of the task id>`)."
  "task-")

(def ^{:stratum 0} plan-task-id #uuid "0b5e7a3c-5f0e-4c55-9a43-1d7f6f0a2c11")

(def ^{:stratum 0} observed
  "What each probe phase saw of the worktree it ran in, in run order. Its
   :task-id is the plan task's in that task's sub-workflow, nil in the
   spec's own run."
  (atom []))

(defn ^{:stratum 0} git!
  "Trimmed stdout of `isolation/git!` run in `dir` with the JVM's launch
   environment, which that helper scrubs of every GIT_* variable."
  [dir & args]
  (str/trim (:out (apply isolation/git! (isolation/launch-env) dir args))))

(defn ^{:stratum 0} canonical [path] (str (fs/canonicalize path)))

(defn ^{:stratum 0} redirect-dot
  "`acquire!` with a \".\" or absent repo path (the worktree executor reads
   absent as \".\") pointed at `cwd-repo`, a throwaway repository standing in
   for the working directory's."
  [acquire! cwd-repo]
  (fn [executor task-id env-config]
    (acquire! executor task-id (isolation/redirect-repo-path env-config cwd-repo))))

(defn ^{:stratum 0} home-config-loader
  "`load-merged-config` reading the user config from `home`."
  [load-config home]
  (fn
    ([] (load-config (str (fs/path home "config.edn"))))
    ([path] (load-config path))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} run-spec!
  "Run a spec whose source dir is `source-dir` through
   `run-workflow-from-spec!`, with the collaborators that reach an LLM, the
   operator channel or the user's config stubbed, the miniforge home at
   `home`, and a \".\" repo path sent to `cwd-repo`."
  [source-dir cwd-repo home]
  (let [;; The plan phase's gate decision is refused without a durable sink.
        stream (es/create-event-stream {:sinks [(es/durable-sink (constantly nil))]})
        workflow {:workflow/id probe-phase
                  :workflow/version "1.0.0"
                  :workflow/pipeline [{:phase :plan} {:phase probe-phase}]}
        spec {:spec/title "probe"
              :spec/workflow-type probe-phase
              :spec/source-dir source-dir
              ;; A plan in the spec: the plan phase calls no agent.
              :spec/raw-data {:plan/tasks [{:task/id plan-task-id
                                            :task/description "probe"
                                            :task/type :implement
                                            :task/dependencies []}]}}]
    (with-redefs-fn
      {#'gc-hooks/run-gc-pass-best-effort! (constantly nil)
       #'gc-hooks/enqueue-workflow-gc-best-effort! (constantly nil)
       #'execution-mode/allowed-mode! (constantly :local)
       #'setup/load-or-create-workflow (constantly workflow)
       #'context/create-llm-client (constantly (llm/mock-client {}))
       #'context/resolve-acting (constantly nil)
       #'context/require-operator? (constantly false)
       #'sandbox/infer-repo-url (constantly nil)
       #'execution/create-artifact-store (constantly nil)
       #'es/create-event-stream (constantly stream)
       #'supervisory/attach! (constantly nil)
       #'correlator/attach! (constantly nil)
       #'display/start-progress! (constantly (constantly nil))
       #'control/register-workflow-control! (constantly nil)
       #'control/release-workflow-control! (constantly nil)
       #'dashboard/print-dashboard-status! (constantly nil)
       #'provenance/print-runtime-provenance! (constantly nil)
       #'preflight/run-backend-preflight! (constantly nil)
       #'spec-kanban/start-spec! (fn [input _provenance] [nil input])
       #'spec-kanban/finish-spec! (constantly nil)
       #'sut/trigger-meta-loop-after-workflow! (constantly nil)
       #'config/miniforge-home (constantly home)
       #'config/load-merged-config (home-config-loader config/load-merged-config home)
       #'config/user-config-requires-governed? (constantly false)
       #'dag/acquire-environment! (redirect-dot dag/acquire-environment! cwd-repo)}
      (fn []
        (with-out-str
          (sut/run-workflow-from-spec! spec {:quiet true}))))))

(defn ^{:stratum 1} init-repo!
  "A repository at `dir` on branch main, one commit holding the file at
   relative path `file`. Returns its canonical path."
  [dir file]
  (fs/create-dirs (fs/parent (fs/path dir file)))
  (git! dir "init" "--quiet" "-b" isolation/host-branch)
  (doseq [entry isolation/host-config]
    (apply git! dir (isolation/config-args dir entry)))
  (spit (str (fs/path dir file)) "{:spec/title \"probe\"}\n")
  (git! dir "add" file)
  (git! dir "commit" "--quiet" "--no-verify" "-m" "seed")
  (canonical dir))

(defn ^{:stratum 1} task-branches [repo]
  (remove str/blank? (str/split-lines (git! repo "branch" "--list" (str task-branch-prefix "*")
                                            "--format=%(refname:short)"))))

(defn ^{:stratum 1} record-worktree
  "Complete the probe phase, recording the repository and branch of the
   worktree it ran in and whether that worktree holds the spec's file."
  [ctx]
  (let [worktree (:execution/worktree-path ctx)
        common-dir (canonical (git! worktree "rev-parse" "--path-format=absolute"
                                    "--git-common-dir"))
        branch (git! worktree "rev-parse" "--abbrev-ref" "HEAD")
        spec-present? (fs/exists? (fs/path worktree spec-file))]
    (swap! observed conj {:task-id (get-in ctx [:execution/input :task/id])
                          :common-dir common-dir
                          :branch branch
                          :spec-present? spec-present?})
    (-> ctx
        (assoc-in [:phase :status] :completed)
        (assoc-in [:phase :result] (phase/success nil "ok" {})))))

;------------------------------------------------------------------------------ Layer 2

(defmethod ^{:stratum 2} phase/get-phase-interceptor-method :spec-repo-worktree-probe
  [config]
  {:name probe-phase
   :config (phase/merge-with-defaults config)
   :enter #(phase/enter-context % probe-phase :workflow-tester [] probe-budget
                                (System/currentTimeMillis) nil)
   :leave record-worktree
   :error (fn [ctx _ex] ctx)})

(deftest ^{:stratum 2} a-spec-in-another-repository-gets-its-worktrees-from-it-test
  (fs/with-temp-dir [root {:prefix "mf-spec-repo-"}]
    (let [spec-repo (init-repo! (fs/path root "spec-repo") spec-file)
          cwd-repo (init-repo! (fs/path root "cwd-repo") "seed.edn")
          source-dir (str (fs/parent (fs/path spec-repo spec-file)))
          home (str (fs/create-dirs (fs/path root "home")))
          spec-git-dir (canonical (fs/path spec-repo ".git"))]
      (reset! observed [])
      (run-spec! source-dir cwd-repo home)
      (is (= [plan-task-id nil] (mapv :task-id @observed))
          "the plan task's sub-workflow ran the probe phase, then the spec's own run did")
      (doseq [{:keys [task-id common-dir branch spec-present?]} @observed
              :let [run (if task-id "a task of its plan" "its own run")]]
        (testing (str "given a spec in another repository → the worktree of " run " is in that repository")
          (is (= spec-git-dir common-dir))
          (is spec-present?))
        (testing (str "given a spec in another repository → the task branch of " run " is created there")
          (is (str/starts-with? (str branch) task-branch-prefix))
          (is (some #{branch} (task-branches spec-repo)))))
      (testing "given a spec in another repository → the working directory's repository gets no task branch"
        (is (empty? (task-branches cwd-repo)))))))

(phase/register-phase-defaults! probe-phase {:phase probe-phase :agent :workflow-tester
                                             :gates [] :budget probe-budget})
