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
   deadline. The other is the clj-kondo this repository declares in its own
   .miniforge/config.edn, given the defect Linux dogfood run 27 shipped."
  (:require [ai.miniforge.gate.git-fixtures :as git-fixture]
            [ai.miniforge.gate.lint.check-test :as check-test]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} short-timeout-ms
  "A deadline the outliving command below cannot meet."
  300)

(def ^{:stratum 0} outliving-command
  "A linter that outlives `short-timeout-ms` by far. The changed paths the
   gate appends land in the shell's positional parameters, unused."
  ["sh" "-c" "sleep 600"])

(defn ^{:stratum 0} workspace-root?
  "True when DIR holds workspace.edn: the root of this repository."
  [dir]
  (.exists (io/file dir "workspace.edn")))

(defn ^{:stratum 0} working-dir
  "The test JVM's working directory: the repo root, or projects/miniforge
   when the project's test runner starts it."
  []
  (.getAbsoluteFile (io/file (System/getProperty "user.dir"))))

(defn ^{:stratum 0} ancestors-of
  "DIR and each directory above it, nearest first."
  [dir]
  (take-while some? (iterate #(.getParentFile ^java.io.File %) dir)))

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
  "A namespace whose fn `f` a round changes and a later round restores."
  "src/a/x.clj")

(def ^{:stratum 0} callee-at-base
  "`f` at the task base: three args, as its caller calls it."
  "(ns a.x)\n(defn f [a b c] [a b c])\n")

(def ^{:stratum 0} callee-in-round-1
  "`f` as round 1 rewrote it, with two args."
  "(ns a.x)\n(defn f [a b] [a b])\n")

(def ^{:stratum 0} caller-path
  "The namespace calling `f` with three args."
  "src/a/y.clj")

(defn ^{:stratum 0} caller-source
  "The caller, with COMMENT after its call so a round can change it."
  [comment]
  (str "(ns a.y (:require [a.x :as x]))\n(x/f 1 2 3)\n;; " comment "\n"))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} repo-file
  "PATH under this repository's root."
  [path]
  (let [root (first (filter workspace-root? (ancestors-of (working-dir))))]
    (io/file root path)))

(deftest ^{:stratum 1} test-a-linter-past-its-deadline-denies
  (testing "given a command past its :timeout-ms → denied with the deadline"
    (let [dir    (git-fixture/temp-git-repo
                  {".miniforge/config.edn" (check-test/declaration-edn outliving-command :timeout-ms short-timeout-ms)})
          base   (git-fixture/head-of dir)
          _      (check-test/write! dir {"src/wide.clj" check-test/wide-src})
          result (check-test/check dir base)]
      (is (false? (:passed? result)))
      (is (str/includes? (-> result :errors first :message) (str short-timeout-ms " ms"))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-this-repo-s-clj-kondo-denies-run-27-s-defonce
  (let [dir  (git-fixture/temp-git-repo
              {".miniforge/config.edn" (slurp (repo-file ".miniforge/config.edn"))
               run-27-path             "(ns ai.miniforge.tool.operational)\n"})
        base (git-fixture/head-of dir)]
    (testing "given run 27's defonce with a docstring → denied with clj-kondo's error"
      (check-test/write! dir {run-27-path run-27-source})
      (let [error (-> (check-test/check dir base) :errors first)]
        (is (= :clj-kondo (:linter error)))
        (is (= [run-27-path] (:files error)))
        (is (str/includes? (:message error) "clojure.core/defonce is called with 3 args but expects 2"))))
    (testing "given only a warning → passes: the declaration fails on errors only"
      (check-test/write! dir {run-27-path warning-only-source})
      (is (= [true nil] ((juxt :passed? :errors) (check-test/check dir base)))))))

(deftest ^{:stratum 2} test-an-earlier-round-s-lint-cannot-deny-a-later-one
  (testing "given round 1 changed f's arity and round 2 restored it → round 2's caller passes"
    (let [dir  (git-fixture/temp-git-repo
                {".miniforge/config.edn" (slurp (repo-file ".miniforge/config.edn"))
                 ".clj-kondo/config.edn" "{}"
                 callee-path             callee-at-base
                 caller-path             (caller-source "base")})
          base (git-fixture/head-of dir)]
      (check-test/write! dir {callee-path callee-in-round-1})
      (is (true? (:passed? (check-test/check dir base))) "round 1 lints only a.x, which is clean")
      (check-test/write! dir {callee-path callee-at-base
                              caller-path (caller-source "round 2")})
      (is (= [true nil] ((juxt :passed? :errors) (check-test/check dir base)))))))
