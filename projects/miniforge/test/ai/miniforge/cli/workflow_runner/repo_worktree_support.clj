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
(ns ai.miniforge.cli.workflow-runner.repo-worktree-support
  "Shared parts of the integration tests that run the CLI on a file in
   another repository than the working directory's: throwaway repositories,
   a probe phase that records the worktree it ran in, and
   `with-throwaway-host`, which keeps the process's own checkout and the
   user's miniforge home from being written to."
  (:require
   [ai.miniforge.automation-edge-correlator.interface :as correlator]
   [ai.miniforge.cli.workflow-runner.context :as context]
   [ai.miniforge.cli.workflow-runner.control :as control]
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.event-stream.interface :as es]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.phase.interface :as phase]
   [ai.miniforge.supervisory-state.interface :as supervisory]
   [ai.miniforge.workflow.isolation-support :as isolation]
   [ai.miniforge.workflow.runner-environment :as env]
   [babashka.fs :as fs]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} probe-phase :repo-worktree-probe)

(def ^{:stratum 0} probe-budget
  "The smallest budget a phase accepts; the probe phase makes no LLM call."
  {:tokens 1 :iterations 1 :time-seconds 1})

(def ^{:stratum 0} source-file
  "Path, inside its repository, of the file a run is started from. A
   subdirectory, so its directory differs from the repository root."
  "work/spec.edn")

(def ^{:stratum 0} task-branch-prefix
  "Prefix of the branch the worktree executor creates for a task worktree
   (`task-<first 8 chars of the task id>`)."
  "task-")

(def ^{:stratum 0} probe-status
  "Status the probe phase ends with; a test redefines it to fail a run."
  :completed)

(def ^{:stratum 0} observed
  "What each probe phase saw of the worktree it ran in, in run order. Its
   :task-id is the plan task's in that task's sub-workflow, nil in a
   top-level run."
  (atom []))

(defn ^{:stratum 0} git!
  "Trimmed stdout of `isolation/git!` run in `dir` with the JVM's launch
   environment, which that helper scrubs of every GIT_* variable."
  [dir & args]
  (str/trim (:out (apply isolation/git! (isolation/launch-env) dir args))))

(defn ^{:stratum 0} canonical [path] (str (fs/canonicalize path)))

(defn ^{:stratum 0} home-config-loader
  "`load-merged-config` reading the user config from `home`."
  [load-config home]
  (fn
    ([] (load-config (str (fs/path home "config.edn"))))
    ([path] (load-config path))))

(defn ^{:stratum 0} events-dir [home] (str (fs/path home "events")))

(defn ^{:stratum 0} work-file
  "Name of the file the probe phase of task `task-id` leaves behind."
  [task-id]
  (str (or task-id "run") ".probe"))

(defn ^{:stratum 0} work-files
  "Names of the files probe phases left in `worktree`."
  [worktree]
  (set (map (comp str fs/file-name) (fs/glob worktree "*.probe"))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} with-throwaway-host
  "Call `f` with the miniforge home at `home`, the collaborators that reach
   an LLM or the operator channel stubbed, and the working directory's
   repository stood in for by `cwd-repo`: a \".\" or absent repo path, which
   the runner resolves against the working directory, is pointed at it
   before anything is restored into it or a worktree is cut from it."
  [home cwd-repo f]
  (let [create-stream es/create-event-stream
        sinks {:config {:observability {:event-sinks [{:type :file :base-dir (events-dir home)}]}}}]
    (with-redefs [config/miniforge-home (constantly home)
                  config/load-merged-config (home-config-loader config/load-merged-config home)
                  config/user-config-requires-governed? (constantly false)
                  context/create-llm-client (constantly (llm/mock-client {}))
                  context/resolve-acting (constantly nil)
                  context/require-operator? (constantly false)
                  control/register-workflow-control! (constantly nil)
                  control/release-workflow-control! (constantly nil)
                  correlator/attach! (constantly nil)
                  env/acquire-execution-environment!
                  (isolation/isolated-acquire env/acquire-execution-environment! cwd-repo)
                  es/create-event-stream (fn [& _] (create-stream sinks))
                  supervisory/attach! (constantly nil)]
      (f))))

(defn ^{:stratum 1} init-repo!
  "A repository at `dir` on branch main, one commit holding the file at
   relative path `file` with `content`. Returns its canonical path."
  [dir file content]
  (fs/create-dirs (fs/parent (fs/path dir file)))
  (git! dir "init" "--quiet" "-b" isolation/host-branch)
  (doseq [entry isolation/host-config]
    (apply git! dir (isolation/config-args dir entry)))
  (spit (str (fs/path dir file)) content)
  (git! dir "add" file)
  (git! dir "commit" "--quiet" "--no-verify" "-m" "seed")
  (canonical dir))

(defn ^{:stratum 1} task-branches [repo]
  (remove str/blank? (str/split-lines (git! repo "branch" "--list" (str task-branch-prefix "*")
                                            "--format=%(refname:short)"))))

(defn ^{:stratum 1} record-worktree
  "End the probe phase with `probe-status`, recording the repository and
   branch of the worktree it ran in, whether that worktree holds
   `source-file`, and the files earlier probes left in it. Leaves a file of
   its own, so the phase has work to persist."
  [ctx]
  (let [worktree (:execution/worktree-path ctx)
        task-id (get-in ctx [:execution/input :task/id])
        seen {:task-id task-id
              :common-dir (canonical (git! worktree "rev-parse" "--path-format=absolute"
                                           "--git-common-dir"))
              :branch (git! worktree "rev-parse" "--abbrev-ref" "HEAD")
              :source-present? (fs/exists? (fs/path worktree source-file))
              :work-files (work-files worktree)}]
    (swap! observed conj seen)
    (spit (str (fs/path worktree (work-file task-id))) "probed\n")
    (-> ctx
        (assoc-in [:phase :status] probe-status)
        (assoc-in [:phase :result] (if (= :completed probe-status)
                                     (phase/success nil "ok" {})
                                     (phase/error nil "probe" "probe failed" {}))))))

;------------------------------------------------------------------------------ Layer 2

(defmethod ^{:stratum 2} phase/get-phase-interceptor-method :repo-worktree-probe
  [config]
  {:name probe-phase
   :config (phase/merge-with-defaults config)
   :enter #(phase/enter-context % probe-phase :workflow-tester [] probe-budget
                                (System/currentTimeMillis) nil)
   :leave (fn [ctx] (record-worktree ctx))
   :error (fn [ctx _ex] ctx)})

(phase/register-phase-defaults! probe-phase {:phase probe-phase :agent :workflow-tester
                                             :gates [] :budget probe-budget})
