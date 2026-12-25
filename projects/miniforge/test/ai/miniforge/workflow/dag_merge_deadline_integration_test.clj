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
(ns ai.miniforge.workflow.dag-merge-deadline-integration-test
  "A multi-parent task's merge runs its host git under the run's deadline
   (N11 §2.2): `merge-parents` binds it, and `merge-git/run-git` stops git
   there. Here, not in the workflow component: it starts git processes
   and waits for a deadline."
  (:require
   [ai.miniforge.workflow.dag-merge :as dag-merge]
   [ai.miniforge.workflow.dag-merge-git :as merge-git]
   [ai.miniforge.workflow.dag-sub-workflow :as dag-sub-workflow]
   [ai.miniforge.workflow.messages :as messages]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} multi-parent-task
  {:task/id :c :task/deps [:a :b]})

(defn- ^{:stratum 0} git-by
  "`merge-git/run-git` ARGS in this directory under DEADLINE-MS, with the
   milliseconds it took."
  [deadline-ms & args]
  (let [started (System/currentTimeMillis)
        result  (binding [merge-git/*deadline-ms* deadline-ms]
                  (apply merge-git/run-git "." args))]
    [result (- (System/currentTimeMillis) started)]))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} deadline-seen-by-the-merge
  "The `merge-git/*deadline-ms*` a multi-parent task's merge runs under,
   for a parent run CONTEXT."
  [context]
  (let [seen (atom ::unset)]
    (with-redefs [dag-merge/merge-parent-branches! (fn [_ _] (reset! seen merge-git/*deadline-ms*) {})]
      (dag-sub-workflow/task-sub-opts context multi-parent-task))
    @seen))

(deftest ^{:stratum 1} test-merge-git-ends-at-the-deadline
  (let [now (System/currentTimeMillis)]
    (testing "given a deadline ahead → git runs as before"
      (let [[{:keys [exit out]}] (git-by (+ now 10000) "--version")]
        (is (zero? exit))
        (is (re-find #"git version" out))))
    (testing "given a passed deadline → git is not started"
      (let [[result took] (git-by (dec now) "--version")]
        (is (= {:exit -1 :out "" :err (messages/t :dag.merge/git-deadline-passed)} result))
        (is (< took 1000))))
    (testing "given a git step that hangs → it is stopped at the deadline"
      (let [[{:keys [exit err]} took] (git-by (+ (System/currentTimeMillis) 300)
                                              "-c" "alias.hang=!sleep 30" "hang")]
        (is (= -1 exit))
        (is (= (messages/t :dag.merge/git-deadline-passed) err))
        (is (< took 5000) "stopped at the deadline, not after the 30 s sleep")))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-merge-runs-under-the-runs-deadline
  (testing "given a run with a deadline → the merge runs under it, and given none → under none"
    (is (= 1234 (deadline-seen-by-the-merge {:execution/time-limit {:time-limit-ms 1 :deadline-ms 1234}})))
    (is (nil? (deadline-seen-by-the-merge {})))))

(comment
  (clojure.test/run-tests 'ai.miniforge.workflow.dag-merge-deadline-integration-test))
