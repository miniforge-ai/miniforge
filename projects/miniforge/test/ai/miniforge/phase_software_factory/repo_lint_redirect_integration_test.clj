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
(ns ai.miniforge.phase-software-factory.repo-lint-redirect-integration-test
  "Dogfood finding 56: an over-budget namespace (stratum-lint SL003) must be
   denied by the implement gates, before verify, and the linter's own output
   must reach the implementer's redirect prompt. Task commits are hook-free,
   so the repo's pre-commit stratum-lint never runs on them. That the
   implement gates include :repo-lint is pinned by implement-test's
   default-config-test and workflow's repo-lint-wiring-test."
  (:require [ai.miniforge.agent.interface :as agent]
            [ai.miniforge.gate.interface :as gate]
            [ai.miniforge.phase-software-factory.implement :as implement]
            [clojure.java.shell :as shell]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} sl003-line
  "The line stratum-lint prints for privacy_filter.clj in run 15, at the
   path of the stand-in namespace below."
  (str "src/privacy_filter.clj:1:1: SL003 file uses 4 distinct layers (max 3); "
       "split the namespace or extract a component"))

(defn ^{:stratum 0} git!
  "Run git in DIR."
  [dir & args]
  (apply shell/sh "git" "-C" dir args))

(defn ^{:stratum 0} write!
  "Write `files` ({path content}) under DIR."
  [dir files]
  (doseq [[path content] files]
    (let [f (java.io.File. ^String dir ^String path)]
      (.mkdirs (.getParentFile f))
      (spit f content))))

(defn ^{:stratum 0} gate-failures
  "The workflow's projection of a gate run onto :phase/gate-failures
   (execution-transition/apply-gate-validation): failed gates, :gate and
   :errors only."
  [gate-result]
  (->> (:results gate-result)
       (remove gate/passed?)
       (mapv #(-> (select-keys % [:gate :errors])
                  (update :errors (fnil vec []))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} task-worktree
  "A git repo with `files` ({path content}) committed. Returns [dir base-sha]."
  [files]
  (let [dir (str (Files/createTempDirectory "repo-lint-redirect" (make-array FileAttribute 0)))]
    (git! dir "init" "-q")
    (git! dir "config" "user.email" "test@test")
    (git! dir "config" "user.name" "test")
    (git! dir "config" "commit.gpgsign" "false")
    (write! dir files)
    (git! dir "add" "-A")
    (git! dir "commit" "-q" "-m" "base")
    [dir (str/trim (:out (git! dir "rev-parse" "HEAD")))]))

(def ^{:stratum 1} base-files
  "The task's base commit: a repo declaring a stratum-lint stand-in that
   prints `sl003-line` and exits 1, as stratum-lint does on a finding."
  {".miniforge/config.edn"
   (pr-str {:repo-lint/linters [{:id         :stratum-lint
                                 :extensions ["clj"]
                                 :command    ["sh" "-c" (str "echo '" sl003-line "'; exit 1") "stratum-lint"]}]})
   "src/narrow.clj" "(ns narrow)\n"})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} an-sl003-file-is-redirected-to-the-implementer-before-verify-test
  (let [[dir base] (task-worktree base-files)
        _          (write! dir {"src/privacy_filter.clj" "(ns privacy-filter)\n"})
        ctx        {:execution/id (random-uuid)
                    :execution/worktree-path dir
                    :execution/input {:title "Add privacy filter" :description "N08" :intent "testing"}}
        result     (gate/check-gates [:repo-lint] {:code/base-refs [base]} ctx)
        failures   (gate-failures result)
        {:keys [task]} (implement/build-implement-task
                        (assoc-in ctx [:execution/phase-results :implement :phase/gate-failures] failures))
        text       (agent/implementer-task->text task)]
    (testing "given an attempt that adds an over-budget namespace → the gate denies it"
      (is (false? (:passed? result)))
      (is (= [:repo-lint] (mapv :gate failures))))
    (testing "the redirect prompt carries the linter's output and the file to fix"
      (is (str/includes? text "[repo-lint]"))
      (is (str/includes? text sl003-line))
      ;; sl003-line names the path too, so match the structured :files line.
      (is (str/includes? text "\n  files to fix: src/privacy_filter.clj")))))
