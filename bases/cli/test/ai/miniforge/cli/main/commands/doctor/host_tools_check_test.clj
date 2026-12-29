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
(ns ai.miniforge.cli.main.commands.doctor.host-tools-check-test
  "Tests for `mf doctor`'s optional git --no-lazy-fetch and ripgrep checks.
   They stub `checks/run-command`, so they pass on a host with an old git
   and no ripgrep."
  (:require
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.cli.main.commands.doctor.checks :as checks]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} last-two-specs
  "Return the last two entries of `command-check-specs` for a stub backend."
  []
  (let [specs (checks/command-check-specs :opencode)]
    (subvec (vec specs) (- (count specs) 2))))

(defn ^{:stratum 0} run-with-stub
  "Run a check spec using `stub-fn` as `run-command`."
  [spec stub-fn]
  (with-redefs [checks/run-command stub-fn]
    (checks/command-check spec)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} command-check-specs-ends-with-optional-host-tool-checks-test
  (testing "last two specs are git --no-lazy-fetch and rg --version, both optional"
    (let [[git-lf rg] (last-two-specs)]
      (is (= ["git" "--no-lazy-fetch" "version"] (:check/argv git-lf)))
      (is (= false (:check/required? git-lf)))
      (is (= ["rg" "--version"] (:check/argv rg)))
      (is (= false (:check/required? rg))))))

(deftest ^{:stratum 1} git-no-lazy-fetch-exits-129-test
  (testing "git exits 129 with 'unknown option: --no-lazy-fetch'"
    (let [stderr "unknown option: --no-lazy-fetch"
          stub   (fn [_argv] {:exit 129 :out "" :err stderr})
          spec   (checks/git-lazy-fetch-spec)
          result (run-with-stub spec stub)]
      (testing "check fails"
        (is (false? (:check/ok? result))))
      (testing "detail holds the exit code and the stderr line"
        (is (str/includes? (:check/detail result) "129"))
        (is (str/includes? (:check/detail result) "unknown option: --no-lazy-fetch")))
      (testing "details hold the hint about the PR fix and rebased branch"
        (is (seq (:check/details result)))
        (let [hint (first (:check/details result))]
          (is (string? hint))
          (is (str/includes? hint "git 2.45")))))))

(deftest ^{:stratum 1} ripgrep-not-on-path-test
  (testing "rg not on PATH — run-command returns nil"
    (let [stub   (fn [_argv] nil)
          spec   (checks/ripgrep-spec)
          result (run-with-stub spec stub)]
      (testing "check fails"
        (is (false? (:check/ok? result))))
      (testing "detail is the not-found message"
        (is (str/includes? (:check/detail result) "not found on PATH")))
      (testing "details hold the hint about context_grep"
        (is (seq (:check/details result)))
        (let [hint (first (:check/details result))]
          (is (string? hint))
          (is (str/includes? hint "context_grep")))))))

(deftest ^{:stratum 1} both-host-tools-pass-when-commands-exit-0-test
  (testing "both checks pass and have no details when commands exit 0"
    (let [stub (fn [[cmd & _]]
                 (cond
                   (= cmd "git") {:exit 0 :out "git version 2.47.0" :err ""}
                   (= cmd "rg")  {:exit 0 :out "ripgrep 14.1.1" :err ""}
                   :else         nil))
          [git-lf-spec rg-spec] (last-two-specs)
          git-result (run-with-stub git-lf-spec stub)
          rg-result  (run-with-stub rg-spec stub)]
      (is (true? (:check/ok? git-result)))
      (is (= [] (:check/details git-result)))
      (is (true? (:check/ok? rg-result)))
      (is (= [] (:check/details rg-result))))))
