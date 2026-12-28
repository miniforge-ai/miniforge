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
  "The :lint, :stale-references and :format gates as registered, with
   `subprocess/run-bounded` stubbed: a git read that ends without exiting
   denies with an error marked :check/unfinished, and so does a git that
   exits outside the exits the gate reads as answers."
  (:require [ai.miniforge.gate.format]
            [ai.miniforge.gate.git-fixtures :refer [ended exited git-failed host-ctx]]
            [ai.miniforge.gate.lint]
            [ai.miniforge.gate.registry :as registry]
            [ai.miniforge.gate.stale-references.check]
            [ai.miniforge.subprocess.interface :as subprocess]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} answering
  "A stand-in for `subprocess/run-bounded` under which a command whose argv
   holds ARG is stopped at its deadline, and every other one exits 0
   printing OUT."
  [arg out]
  (fn [argv _opts]
    (if (some #{arg} argv)
      (ended :timed-out)
      (exited 0 out))))

(defn- ^{:stratum 0} declaring
  "A stand-in for `subprocess/run-bounded` under which a command whose argv
   holds ARG is stopped at its deadline, the base tree lists a config
   declaring one formatter, and every other command exits 0 printing a
   commit."
  [arg]
  (fn [argv _opts]
    (cond
      (some #{arg} argv)        (ended :timed-out)
      (some #{"ls-tree"} argv)  (exited 0 ".miniforge/config.edn\n")
      (some #{"cat-file"} argv) (exited 0 (pr-str {:format/formatters [{:id :fmt :command ["fmt"] :extensions ["clj"]}]}))
      :else                     (exited 0 "0123abcd\n"))))

(defn- ^{:stratum 0} unfinished-errors
  "[type marked?] for each error of RESULT when it denies, where marked?
   says the error carries :check/unfinished."
  [result]
  (when (false? (:passed? result))
    (mapv (juxt :type (comp string? :check/unfinished)) (:errors result))))

(defn- ^{:stratum 0} gate-check
  "GATE's registered check of ARTIFACT on `host-ctx`."
  [gate artifact]
  ((get (registry/get-gate gate) :check) artifact host-ctx))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-lint-denies-when-a-git-read-does-not-finish
  (let [artifact {:code/base-refs ["base"]}]
    (testing "given git exits 128 → denied, marked unfinished"
      (with-redefs [subprocess/run-bounded (constantly git-failed)]
        (is (= [[:lint-git-unfinished true]] (unfinished-errors (gate-check :lint artifact))))))
    (testing "given the base resolution times out → denied, marked unfinished"
      (with-redefs [subprocess/run-bounded (answering "--verify" "")]
        (is (= [[:lint-git-unfinished true]] (unfinished-errors (gate-check :lint artifact))))))
    (testing "given the base resolves and the declaration's listing times out → denied"
      (with-redefs [subprocess/run-bounded (answering "ls-tree" "0123abcd\n")]
        (is (= [[:lint-git-unfinished true]] (unfinished-errors (gate-check :lint artifact))))))))

(deftest ^{:stratum 1} test-stale-references-denies-when-a-git-read-does-not-finish
  (let [artifact {:code/base-refs ["base"] :code/files [{:path "src/a.clj" :content "(ns a)"}]}]
    (testing "given git exits 128 → denied, marked unfinished"
      (with-redefs [subprocess/run-bounded (constantly git-failed)]
        (is (= [[:stale-references-git-unfinished true]] (unfinished-errors (gate-check :stale-references artifact))))))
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

(deftest ^{:stratum 1} test-format-denies-when-a-git-read-does-not-finish
  (testing "given git exits 128 → denied, marked unfinished"
    (with-redefs [subprocess/run-bounded (constantly git-failed)]
      (is (= [[:format-git-unfinished true]] (unfinished-errors (gate-check :format {:code/base-refs ["base"]}))))))
  (testing "given the task base's read times out while an older base resolves → denied, the unfinished error alone"
    (with-redefs [subprocess/run-bounded (declaring "task-base^{commit}")]
      (is (= [[:format-git-unfinished true]]
             (unfinished-errors (gate-check :format {:code/base-refs ["task-base" "older-base"]}))))))
  (testing "given the declaration's read or the changed files' listing times out → denied, the unfinished error alone"
    (doseq [arg ["cat-file" "diff"]]
      (with-redefs [subprocess/run-bounded (declaring arg)]
        (is (= [[:format-git-unfinished true]] (unfinished-errors (gate-check :format {:code/base-refs ["base"]}))))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
