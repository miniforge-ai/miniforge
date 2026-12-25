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
(ns ai.miniforge.gate.git-unfinished-gates-test
  "The :lint and :stale-references gates as registered, with
   `subprocess/run-bounded` stubbed: a git read that ends without exiting
   denies with an error marked :check/unfinished, where a git that exits
   nonzero still gives the gate's skip."
  (:require [ai.miniforge.gate.lint]
            [ai.miniforge.gate.registry :as registry]
            [ai.miniforge.gate.stale-references.check]
            [ai.miniforge.subprocess.interface :as subprocess]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private host
  "A local-run context: a worktree path, no executor."
  {:execution/worktree-path "/w"})

(def ^{:stratum 0} ^:private failed
  "A git that ran and exited 128, as one outside a repository does."
  {:outcome :exited :exit 128 :out "" :err ""})

(defn- ^{:stratum 0} answering
  "A stand-in for `subprocess/run-bounded` under which a command whose argv
   holds ARG is stopped at its deadline, and every other one exits 0
   printing OUT."
  [arg out]
  (fn [argv _opts]
    (if (some #{arg} argv)
      {:outcome :timed-out :out "" :err ""}
      {:outcome :exited :exit 0 :out out :err ""})))

(defn- ^{:stratum 0} unfinished-errors
  "[type marked?] for each error of RESULT when it denies, where marked?
   says the error carries :check/unfinished."
  [result]
  (when (false? (:passed? result))
    (mapv (juxt :type (comp string? :check/unfinished)) (:errors result))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} gate-check
  "GATE's registered check of ARTIFACT on `host`."
  [gate artifact]
  ((get (registry/get-gate gate) :check) artifact host))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-lint-denies-when-a-git-read-does-not-finish
  (let [artifact {:code/base-refs ["base"]}]
    (testing "given git exits nonzero → the gate's skip, as before"
      (with-redefs [subprocess/run-bounded (constantly failed)]
        (is (true? (:passed? (gate-check :lint artifact))))))
    (testing "given the base resolution times out → denied, marked unfinished"
      (with-redefs [subprocess/run-bounded (answering "--verify" "")]
        (is (= [[:lint-git-unfinished true]] (unfinished-errors (gate-check :lint artifact))))))
    (testing "given the base resolves and the declaration's listing times out → denied"
      (with-redefs [subprocess/run-bounded (answering "ls-tree" "0123abcd\n")]
        (is (= [[:lint-git-unfinished true]] (unfinished-errors (gate-check :lint artifact))))))))

(deftest ^{:stratum 2} test-stale-references-denies-when-a-git-read-does-not-finish
  (let [artifact {:code/base-refs ["base"] :code/files [{:path "src/a.clj" :content "(ns a)"}]}]
    (testing "given git exits nonzero → the gate's skip, as before"
      (with-redefs [subprocess/run-bounded (constantly failed)]
        (is (true? (:passed? (gate-check :stale-references artifact))))))
    (testing "given its first probe times out → denied, marked unfinished"
      (with-redefs [subprocess/run-bounded (answering "--git-dir" "")]
        (is (= [[:stale-references-git-unfinished true]]
               (unfinished-errors (gate-check :stale-references artifact))))))
    (testing "given only the base resolution times out → denied"
      (with-redefs [subprocess/run-bounded (answering "--verify" "")]
        (is (= [[:stale-references-git-unfinished true]]
               (unfinished-errors (gate-check :stale-references artifact)))))))
  (testing "given only the read of a changed file's content times out → denied"
    (with-redefs [subprocess/run-bounded (answering "sh" "")]
      (is (= [[:stale-references-git-unfinished true]]
             (unfinished-errors (gate-check :stale-references {:code/file-paths ["src/a.clj"]})))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
