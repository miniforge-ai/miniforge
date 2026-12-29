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
(ns ai.miniforge.workflow.dag-governed-parents-integration-test
  "A governed DAG whose task :c depends on :a and :b. Each parent's run is
   faked as its capsule's: it clones the run's remote, commits, and pushes
   its task branch. :c's run receives both parents with the commits they
   pushed, and the host repository gets no merge. Real git in a temp
   directory."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.workflow.dag-loop :as dag-loop]
   [ai.miniforge.workflow.dag-task-execution :as execution]
   [ai.miniforge.workflow.merge-parent-fixtures :refer [run-git!]]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} identity-args
  "The committer a fake capsule commits as."
  ["-c" "user.name=miniforge-test" "-c" "user.email=test@miniforge.ai" "-c" "commit.gpgsign=false"])

(defn ^{:stratum 0} git-out
  "The trimmed stdout of git ARGS in DIR."
  [dir & args]
  (str/trim (:out (apply run-git! dir args))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} seed-remote!
  "A bare remote under ROOT with main at one commit, and the host's clone of it."
  [root]
  (let [remote (str (fs/file root "remote.git"))
        seed (str (fs/file root "seed"))
        host (str (fs/file root "host"))]
    (run-git! root "init" "-q" "--bare" "-b" "main" remote)
    (run-git! root "clone" "-q" remote seed)
    (spit (str (fs/file seed "README")) "seed\n")
    (run-git! seed "add" "README")
    (apply run-git! seed (concat identity-args ["commit" "-q" "-m" "seed"]))
    (run-git! seed "push" "-q" "origin" "HEAD:main")
    (run-git! root "clone" "-q" remote host)
    {:remote remote :host host}))

(defn ^{:stratum 1} capsule-run
  "A governed task's run, as its capsule makes it: clone REMOTE at the
   :branch opts gives, commit a file named for the task, push task/env-<id>.
   Each call's opts are added to CALLS."
  [root remote calls]
  (fn [_workflow input opts]
    (let [task (name (:task/id input))
          capsule (str (fs/file root (str "capsule-" task)))
          branch (str "task/env-" task)]
      (swap! calls conj opts)
      (run-git! root "clone" "-q" "--branch" (get opts :branch "main") remote capsule)
      (run-git! capsule "checkout" "-q" "-b" branch)
      (spit (str (fs/file capsule (str task ".txt"))) (str task "\n"))
      (run-git! capsule "add" ".")
      (apply run-git! capsule (concat identity-args ["commit" "-q" "-m" task]))
      (run-git! capsule "push" "-q" "origin" branch)
      {:execution/status :completed
       :execution/mode :governed
       :execution/task-branch branch
       :execution/pushed-sha (git-out capsule "rev-parse" "HEAD")})))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-governed-fan-in-gets-its-parents-pushed-commits
  (testing "given governed tasks :a and :b that pushed their branches → :c's
            run forks from :a's branch with both parents at their pushed
            commits, and the host repository holds no merge ref"
    (let [root (str (fs/create-temp-dir {:prefix "dag-governed-parents-"}))]
      (try
        (let [{:keys [remote host]} (seed-remote! root)
              calls (atom [])
              registry (atom (dag/create-branch-registry))
              context {:workflow-id (random-uuid)
                       :llm-backend {:fake true}
                       :execution/workflow {:workflow/pipeline [{:phase :implement} {:phase :done}]}
                       :execution/opts {:execution-mode :governed :repo-path host :repo-url remote :create-pr? false}
                       :execution/mode :governed
                       :execution/run-pipeline-fn (capsule-run root remote calls)
                       :dag/branch-registry registry}
              task (fn [id deps] {:task/id id :task/description (name id) :task/deps deps})]
          (#'dag-loop/register-batch-branches!
           registry {:a (execution/execute-single-task (task :a []) context)
                     :b (execution/execute-single-task (task :b []) context)})
          (reset! calls [])
          (is (dag/ok? (execution/execute-single-task (task :c [:a :b]) context)))
          (let [opts (first @calls)
                pushed #(git-out remote "rev-parse" (str "refs/heads/task/env-" %))]
            (is (= "task/env-a" (:branch opts)))
            (is (= [{:branch "task/env-a" :commit-sha (pushed "a")}
                    {:branch "task/env-b" :commit-sha (pushed "b")}]
                   (:workspace/merge-parents opts))))
          (is (str/blank? (git-out host "for-each-ref" "refs/miniforge/"))))
        (finally (fs/delete-tree root))))))
