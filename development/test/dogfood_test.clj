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
(ns dogfood-test
  "Tests for the dogfood task: prerequisite-status propagates git-clean? map
   fields to :checks and :kanban-moves as the design requires."
  (:require
   [babashka.fs :as fs]
   [clojure.test :refer [deftest is testing]]
   [dogfood :as sut]
   [dogfood-command :as dogfood-command]
   [dogfood-env :as dogfood-env]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private test-spec-path "work/test.spec.edn")

(def ^{:stratum 0} ^:private test-registry
  {:claude {:cmd "claude" :requires-cli? true}})

(def ^{:stratum 0} ^:private test-backend-config
  {:backend/defaults {:current :claude}})

(def ^{:stratum 0} ^:private test-auth {:source :env :token "test-token"})

(def ^{:stratum 0} ^:private kanban-path-a "work/a.spec.edn")

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private kanban-paths [kanban-path-a "work/b.spec.edn"])

(defn- ^{:stratum 1} with-git-clean-stub
  "Calls `f` with all external dependencies of `prerequisite-status`
   replaced by test doubles. `git-clean-result` is the map returned by
   the stubbed `dogfood-env/git-clean?`."
  [git-clean-result f]
  (with-redefs [dogfood-env/git-clean?         (constantly git-clean-result)
                dogfood-env/resolve-github-auth (constantly test-auth)
                dogfood-env/read-edn-file       (fn [p]
                                                  (cond
                                                    (= p dogfood-env/backends-edn-path)
                                                    test-backend-config
                                                    (= p dogfood-env/runtime-backends-path)
                                                    test-registry
                                                    :else nil))
                dogfood-env/command-available?  (constantly true)
                dogfood-command/split-args      (constantly {:spec-path test-spec-path
                                                             :run-flags []})
                dogfood-command/flag-backend    (constantly nil)
                fs/exists?                      (constantly true)]
    (f)))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-prerequisite-status-reflects-git-clean-result
  (testing ":git-clean false for a modified tracked file"
    (with-git-clean-stub {:clean? false :kanban-moves nil}
      (fn []
        (let [result (#'sut/prerequisite-status [test-spec-path])]
          (is (false? (get-in result [:checks :git-clean])))
          (is (nil? (:kanban-moves result)))))))

  (testing ":git-clean true for a tree with only kanban moves"
    (with-git-clean-stub {:clean? true :kanban-moves [kanban-path-a]}
      (fn []
        (let [result (#'sut/prerequisite-status [test-spec-path])]
          (is (true? (get-in result [:checks :git-clean])))
          (is (= [kanban-path-a] (:kanban-moves result)))))))

  (testing ":kanban-moves carries all moved paths beside :checks"
    (with-git-clean-stub {:clean? true :kanban-moves kanban-paths}
      (fn []
        (let [result (#'sut/prerequisite-status [test-spec-path])]
          (is (= kanban-paths (:kanban-moves result)))
          (is (true? (get-in result [:checks :git-clean])))))))

  (testing "clean tree with no kanban moves → :git-clean true, :kanban-moves nil"
    (with-git-clean-stub {:clean? true :kanban-moves nil}
      (fn []
        (let [result (#'sut/prerequisite-status [test-spec-path])]
          (is (true? (get-in result [:checks :git-clean])))
          (is (nil? (:kanban-moves result))))))))
