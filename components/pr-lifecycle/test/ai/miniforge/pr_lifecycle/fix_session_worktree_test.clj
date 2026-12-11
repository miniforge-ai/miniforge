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
(ns ai.miniforge.pr-lifecycle.fix-session-worktree-test
  "A PR controller's CI and review fixes hand the agent the PR's worktree as
   `:execution/worktree-path`, which the implementer's artifact session
   reads, rather than leaving it to the process's cwd."
  (:require
   [ai.miniforge.pr-lifecycle.fix-config :as fix-config]
   [ai.miniforge.pr-lifecycle.fix-trust :as fix-trust]
   [ai.miniforge.pr-lifecycle.fix-head :as fix-head]
   [ai.miniforge.pr-lifecycle.interface :as pr]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} worktree
  "The PR's worktree: any directory but the cwd. Nothing is written to it,
   because the agent stops before it does anything."
  (System/getProperty "java.io.tmpdir"))

(defn ^{:stratum 0} recording-generate-fn
  "A generate-fn that records the `:execution/worktree-path` of each context
   it is given in `seen`, then throws, so no fix is applied, committed or
   pushed."
  [seen]
  (fn [_task context]
    (swap! seen conj (:execution/worktree-path context))
    (throw (ex-info "stop before the agent runs" {}))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} agent-worktrees
  "The worktree path every agent call of `(fix! controller)` was given, for a
   controller at `status` on an open PR."
  [status fix!]
  (let [seen (atom [])
        controller (pr/create-controller "wf-1" "run-1" "task-1"
                                         {:task/id "task-1" :task/title "Add retry"}
                                         :worktree-path worktree
                                         :generate-fn (recording-generate-fn seen))]
    (swap! controller assoc :status status :pr {:pr/id 7 :pr/branch "task-1" :pr/head-sha "c1"})
    ;; The worktree is no git repository and has no origin; the fix loop
    ;; reads origin's tip, HEAD and the git config before a session.
    (with-redefs [fix-head/remote-tip (constantly {:sha "c1"})
                  fix-head/state (constantly {:head "c1" :branch "c1"})
                  fix-config/snapshot (constantly {})
                  fix-trust/admission-refusal! (constantly nil)]
      (fix! controller))
    @seen))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} ci-fix-runs-in-the-worktree-test
  (testing "every agent call of a CI fix is given the PR's worktree"
    (is (= #{worktree}
           (set (agent-worktrees :monitoring-ci
                                 #(pr/handle-ci-failure! % "FAIL in (retry-test)")))))))

(deftest ^{:stratum 2} review-fix-runs-in-the-worktree-test
  (testing "every agent call of a review fix is given the PR's worktree"
    (let [comments [{:comment {:comment/id 1 :comment/body "Rename foo"
                               :comment/path "src/a.clj" :comment/line 3}}]]
      (is (= #{worktree}
             (set (agent-worktrees :monitoring-review
                                   #(pr/handle-review-feedback! % comments))))))))
