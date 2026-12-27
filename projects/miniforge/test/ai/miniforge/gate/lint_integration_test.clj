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
(ns ai.miniforge.gate.lint-integration-test
  "The :lint gate with real linters, which take real time, so these run
   with the project's integration tests; the gate component's
   lint.check-test covers the rest with a stand-in. One linter outlives its
   deadline; a policy rule runs two more. The last is the clj-kondo this repository declares, run in a
   worktree of this repository as in a task's, given run 27's defect, for
   implement's artifact and for verify's. The worktree's declaration is cut
   to that clj-kondo entry: the others (stratum-lint resolves a private
   repository CI cannot fetch) would add their own results to each one."
  (:require [ai.miniforge.gate.git-fixtures :as git-fixture]
            [ai.miniforge.gate.interface :as gate]
            [ai.miniforge.gate.lint.check-test :as check-test]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} short-timeout-ms
  "A deadline the outliving command below cannot meet."
  300)

(def ^{:stratum 0} outliving-command
  "A linter that outlives `short-timeout-ms` by far. The changed paths the
   gate appends land in the shell's positional parameters, unused."
  ["sh" "-c" "sleep 600"])

(defn ^{:stratum 0} repo-root
  "This repository's root: the nearest directory holding workspace.edn
   above the test JVM's working directory (the root, or projects/miniforge
   under the project's test runner)."
  []
  (->> (.getAbsoluteFile (io/file (System/getProperty "user.dir")))
       (iterate #(.getParentFile ^java.io.File %))
       (take-while some?)
       (filter #(.exists (io/file % "workspace.edn")))
       first
       str))

(defn ^{:stratum 0} commit!
  "Write FILES ({path content}) into the worktree DIR and commit them as a
   task base. It runs no hooks: the repo's hooks check work bound for the
   repo, and this commit stays a detached fixture in a temp worktree."
  [dir files]
  (check-test/write! dir files)
  (shell/sh "git" "-C" dir "add" "-A")
  (shell/sh "git" "-C" dir "-c" "user.name=test" "-c" "user.email=test@test"
            "-c" "commit.gpgsign=false" "-c" "core.hooksPath=/dev/null"
            "commit" "-q" "-m" "task base"))

(def ^{:stratum 0} declaration-path
  "Where a repository declares its linters."
  ".miniforge/config.edn")

(defn ^{:stratum 0} clj-kondo-only
  "DECLARATION-EDN, the text of a declaration, with :lint/linters cut to
   its :clj-kondo entry, as EDN text."
  [declaration-edn]
  (pr-str (update (edn/read-string declaration-edn) :lint/linters
                  (fn [linters] (filterv #(= :clj-kondo (:id %)) linters)))))

(def ^{:stratum 0} run-27-path
  "Where run 27 wrote the namespace."
  "components/tool/src/ai/miniforge/tool/operational.clj")

(def ^{:stratum 0} run-27-source
  "Run 27's defect: defonce given a docstring, which it does not take, so
   loading the file throws ArityException. clj-kondo reports it as an
   error."
  (str "(ns ai.miniforge.tool.operational)\n\n"
       "(defonce ^{:private true} circuit-breakers\n"
       "  \"Circuit-breaker state per tool.\"\n"
       "  (atom {}))\n"))

(def ^{:stratum 0} warning-only-source
  "A namespace whose only clj-kondo finding is a warning: an unused binding."
  "(ns ai.miniforge.tool.operational)\n\n(defn breaker [tool] {})\n")

(def ^{:stratum 0} callee-path
  "A namespace whose fn `f` the tests call, change and restore."
  "development/src/lint_fixture/x.clj")

(def ^{:stratum 0} callee-at-base
  "`f` at the task base: three args."
  "(ns lint-fixture.x)\n(defn f [a b c] [a b c])\n")

(def ^{:stratum 0} callee-in-round-1
  "`f` as round 1 rewrote it, with two args."
  "(ns lint-fixture.x)\n(defn f [a b] [a b])\n")

(def ^{:stratum 0} caller-path
  "The namespace calling `f` with three args."
  "development/src/lint_fixture/y.clj")

(defn ^{:stratum 0} caller-source
  "The caller, with COMMENT after its call so a round can change it."
  [comment]
  (str "(ns lint-fixture.y (:require [lint-fixture.x :as x]))\n(x/f 1 2 3)\n;; " comment "\n"))

(def ^{:stratum 0} short-caller-path
  "A namespace a change adds, calling `f` with two args."
  "development/src/lint_fixture/z.clj")

(def ^{:stratum 0} short-caller-source
  "`f` called with one arg too few."
  "(ns lint-fixture.z (:require [lint-fixture.x :as x]))\n(x/f 1 2)\n")

(def ^{:stratum 0} absent-linter
  "A linter whose program does not exist, so it cannot start."
  {:id :absent :extensions ["clj"] :command ["miniforge-no-such-linter"]})

(def ^{:stratum 0} strict-linter
  "A linter with one finding for the first file it is given."
  {:id :strict :extensions ["clj"] :command ["sh" "-c" "echo \"$1:1:1: bad form\"; exit 1" "sh"]})

(def ^{:stratum 0} lint-rule-pack
  "A policy pack whose one rule runs the declared linters at verify."
  {:pack/id "p" :pack/name "P"
   :pack/rules [{:rule/id :test/lint :rule/enabled? true :rule/severity :critical
                 :rule/applies-to {:phases #{:verify}}
                 :rule/detection {:type :capability :capability :lint}
                 :rule/enforcement {:action :hard-halt :message "does not lint"}}]})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} policy-verify-errors
  "The errors of verify's policy gate under `lint-rule-pack`, for one new
   file in a repository that declares LINTERS."
  [linters]
  (let [path    "src/a.clj"
        content "(ns a)\n"
        dir     (git-fixture/temp-git-repo {".miniforge/config.edn" (pr-str {:lint/linters linters})})
        base    (git-fixture/head-of dir)]
    (check-test/write! dir {path content})
    (:errors (gate/check-gate :policy-verify
                              {:code/files [{:path path :content content :action :create}]}
                              {:policy-packs             [lint-rule-pack]
                               :execution/task-base-refs [base]
                               :execution/worktree-path  dir}))))

(defn ^{:stratum 1} with-repo-worktree
  "F called with a detached worktree of this repository's HEAD in a temp
   directory, removed after: a task's worktree, with the bb.edn and tasks
   the declared command runs, and a commit on HEAD that cuts the
   committed declaration to its clj-kondo entry (`clj-kondo-only`)."
  [f]
  (let [root (repo-root)
        dir  (str (Files/createTempDirectory "mf-lint-wt" (make-array FileAttribute 0)))
        add  (shell/sh "git" "-C" root "worktree" "add" "-q" "--detach" dir "HEAD")]
    (when-not (zero? (:exit add))
      (throw (ex-info "git worktree add failed" add)))
    (try
      (commit! dir {declaration-path (clj-kondo-only (slurp (io/file dir declaration-path)))})
      (f dir)
      (finally
        (shell/sh "git" "-C" root "worktree" "remove" "--force" dir)))))

(deftest ^{:stratum 1} test-a-linter-past-its-deadline-denies
  (testing "given a command past its :timeout-ms → denied with the deadline"
    (let [dir    (git-fixture/temp-git-repo
                  {".miniforge/config.edn" (check-test/declaration-edn outliving-command :timeout-ms short-timeout-ms)})
          base   (git-fixture/head-of dir)
          _      (check-test/write! dir {"src/wide.clj" check-test/wide-src})
          result (check-test/check dir base)]
      (is (false? (:passed? result)))
      (is (str/includes? (-> result :errors first :message) (str short-timeout-ms " ms")))
      (is (str/includes? (-> result :errors first :check/unfinished) (str short-timeout-ms " ms"))
          "marked as a check that never finished, not a fault in the code"))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-policy-rule-tells-an-unfinished-linter-from-a-finding
  (testing "given a linter that could not start → denied, marked as a check that never finished"
    (let [[error & others] (policy-verify-errors [absent-linter])]
      (is (nil? others))
      (is (= :test/lint (:code error)))
      (is (str/includes? (str (:check/unfinished error)) "could not start"))))
  (testing "given a finding from another linter too → an ordinary error that names the finding"
    (let [[error] (policy-verify-errors [absent-linter strict-linter])]
      (is (not (contains? error :check/unfinished)))
      (is (str/includes? (str (:message error)) "bad form"))
      (is (not (str/includes? (str (:message error)) "could not start"))))))

(deftest ^{:stratum 2} test-this-repo-s-clj-kondo-denies-run-27-s-defonce
  (with-repo-worktree
    (fn [dir]
      (let [base (git-fixture/head-of dir)]
        (testing "given run 27's defonce with a docstring → denied with clj-kondo's error"
          (check-test/write! dir {run-27-path run-27-source})
          (let [error (-> (check-test/check dir base) :errors first)]
            (is (= :clj-kondo (:linter error)))
            (is (= [run-27-path] (:files error)))
            (is (str/includes? (:message error) "clojure.core/defonce is called with 3 args but expects 2"))))
        (testing "given verify's artifact, which names no base, and the environment's base SHA → denied the same way"
          (let [ctx {:execution/worktree-path dir :execution/environment-metadata {:base-sha base}}]
            (is (= [[run-27-path]] (mapv :files (:errors (gate/check-gate :lint check-test/verify-artifact ctx)))))))
        (testing "given only a warning → passes: the declaration fails on errors only"
          (check-test/write! dir {run-27-path warning-only-source})
          (is (= [true nil] ((juxt :passed? :errors) (check-test/check dir base)))))))))

(deftest ^{:stratum 2} test-a-call-into-an-unchanged-namespace-is-checked
  (with-repo-worktree
    (fn [dir]
      (commit! dir {callee-path callee-at-base})
      (let [base (git-fixture/head-of dir)]
        (testing "given a new caller one arg short into a namespace the change leaves alone → denied"
          (check-test/write! dir {short-caller-path short-caller-source})
          (let [error (-> (check-test/check dir base) :errors first)]
            (is (= [short-caller-path] (:files error)))
            (is (str/includes? (:message error) "lint-fixture.x/f is called with 2 args but expects 3"))))))))

(deftest ^{:stratum 2} test-an-earlier-round-s-lint-cannot-deny-a-later-one
  (with-repo-worktree
    (fn [dir]
      (commit! dir {callee-path callee-at-base caller-path (caller-source "base")})
      (let [base (git-fixture/head-of dir)]
        (testing "given round 1 changed f's arity and round 2 restored it → round 2's caller passes"
          (check-test/write! dir {callee-path callee-in-round-1})
          (is (true? (:passed? (check-test/check dir base))) "round 1 lints only lint-fixture.x, which is clean")
          (check-test/write! dir {callee-path callee-at-base
                                  caller-path (caller-source "round 2")})
          (is (= [true nil] ((juxt :passed? :errors) (check-test/check dir base)))))))))
