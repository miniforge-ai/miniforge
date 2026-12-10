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
(ns ai.miniforge.task-executor.pr-fix-session-test
  "A PR controller with the task-executor generate-fn runs its CI and review
   fixes with the implementer's artifact session in the task's worktree, not
   in the process's cwd."
  (:require
   [ai.miniforge.agent.artifact-session :as session]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.pr-lifecycle.interface :as pr]
   [ai.miniforge.task-executor.generate :as generate]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} worktree
  "The task's worktree: any directory but the cwd. Nothing is written to it,
   because no session is ever created."
  (System/getProperty "java.io.tmpdir"))

(defn ^{:stratum 0} session-workdirs
  "The :workdir of every artifact session `(fix!)` creates. Each creation
   throws, so no agent runs and nothing is committed or pushed."
  [fix!]
  (let [workdirs (atom [])]
    (with-redefs [session/create-session! (fn [opts]
                                            (swap! workdirs conj (:workdir opts))
                                            (throw (ex-info "stop before the agent runs" {})))]
      (fix!))
    @workdirs))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} task-controller
  "A controller built as runner/run-pr-lifecycle! builds one: the task's
   worktree and the task-executor generate-fn, here on a mock LLM client.
   It is at `status` on an open PR."
  [status]
  (doto (pr/create-controller "wf-1" "run-1" "task-1"
                              {:task/id "task-1" :task/title "Add retry"}
                              :worktree-path worktree
                              :generate-fn (generate/create-generate-fn (llm/mock-client {})
                                                                        :max-iterations 1))
    (swap! assoc :status status :pr {:pr/id 7 :pr/branch "task-1" :pr/head-sha "c1"})))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} ci-fix-session-runs-in-the-worktree-test
  (testing "every implementer session of a CI fix is created in the task's worktree"
    (let [controller (task-controller :monitoring-ci)]
      (is (= #{worktree}
             (set (session-workdirs #(pr/handle-ci-failure! controller "FAIL in (retry-test)"))))))))

(deftest ^{:stratum 2} review-fix-session-runs-in-the-worktree-test
  (testing "every implementer session of a review fix is created in the task's worktree"
    (let [controller (task-controller :monitoring-review)
          comments [{:comment {:comment/id 1 :comment/body "Rename foo"
                               :comment/path "src/a.clj" :comment/line 3}}]]
      (is (= #{worktree}
             (set (session-workdirs #(pr/handle-review-feedback! controller comments))))))))
