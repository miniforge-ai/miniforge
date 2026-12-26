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
(ns ai.miniforge.phase-software-factory.implement-round-files-test
  "Every implement round shows the agent its files in scope as they are in
   the worktree. A round after a gate denial, or after verify or review
   sends the task back, gets what the round before it wrote, not what the
   first round read.

   Integration test: it reads and writes a real git repository in a temp
   directory, because what is under test is reading the worktree."
  (:require
   [ai.miniforge.agent.interface :as agent]
   [ai.miniforge.phase.interface :as phase]
   [ai.miniforge.phase.loader :as loader]
   [ai.miniforge.response.interface :as response]
   [ai.miniforge.phase-software-factory.release-test-support :as support]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing use-fixtures]]
   ;; Registers the implement phase's interceptor.
   [ai.miniforge.phase-software-factory.implement]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} in-scope-file
  "src/a.clj")

(def ^{:stratum 0} task-description
  "Change v")

(def ^{:stratum 0} first-content
  "The file as the worktree's commit holds it."
  "(ns a)\n(def v 1)")

(def ^{:stratum 0} second-content
  "The file as a round changed it."
  "(ns a)\n(def v 2)")

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} committed-worktree
  "A temp git repository whose one commit holds `in-scope-file` with
   `first-content`. The commit makes the file part of the repo index the
   context pack reads."
  []
  (let [dir (support/create-temp-worktree)
        f   (io/file dir in-scope-file)]
    (io/make-parents f)
    (spit f first-content)
    (support/sh-must-succeed! dir ["git" "add" in-scope-file])
    (support/sh-must-succeed! dir ["git" "-c" "user.name=test" "-c" "user.email=test@example.invalid"
                                   "commit" "-q" "--no-gpg-sign" "--no-verify" "-m" "base"])
    dir))

(defn ^{:stratum 1} round-ctx
  "The context of a DAG task's first implement round in `worktree`. The
   input has the shape `dag-sub-workflow/task-sub-input` gives a task that
   lists its own files."
  [worktree]
  {:execution/id             (random-uuid)
   :execution/environment-id (random-uuid)
   :execution/worktree-path  worktree
   :execution/input          {:title                    task-description
                              :description              task-description
                              :task/type                :implement
                              :task/acceptance-criteria []
                              :files-in-scope           [in-scope-file]}
   :execution/metrics        {:tokens 0 :duration-ms 0}
   :phase-config             {:phase :implement}})

(defn ^{:stratum 1} enter-round
  "Run implement's enter on `ctx` with the agent stubbed. Returns the
   context it hands on and the content of `in-scope-file` the agent's task
   carried."
  [ctx]
  (let [seen (atom nil)]
    (with-redefs [agent/create-implementer (fn [_] {:type :mock-implementer})
                  agent/invoke (fn [_agent task _ctx]
                                 (reset! seen (->> (:task/existing-files task)
                                                   (filter #(= in-scope-file (:path %)))
                                                   first
                                                   :content))
                                 (response/success nil {:tokens 1 :duration-ms 1}))]
      (let [enter (:enter (phase/get-phase-interceptor {:phase :implement}))]
        [(enter ctx) @seen]))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-later-round-gets-the-files-as-the-round-before-left-them
  (let [worktree (committed-worktree)]
    (try
      (let [[next-ctx first-seen] (enter-round (round-ctx worktree))]
        (testing "given a task's first round → the file as committed"
          (is (= first-content first-seen)))
        (spit (io/file worktree in-scope-file) second-content)
        (testing "given the next round, after the first changed the file → the file as changed"
          (is (= second-content (second (enter-round next-ctx))))))
      (finally
        (support/cleanup-temp-worktree worktree)))))

;------------------------------------------------------------------------------ Test Fixtures
(use-fixtures :each
  (fn [f]
    (phase/reset-phase-loader!)
    (try
      (binding [loader/phase-loader-config-resource support/phase-test-config-resource]
        (f))
      (finally
        (phase/reset-phase-loader!)))))
