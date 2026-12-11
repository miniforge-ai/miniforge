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
(ns ai.miniforge.cli.main.commands.pr-review-test
  "Tests for `run-pr-review!` when the review fails because its scan
   refused a rule, and when its scan skipped a file."
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.cli.main.commands.pr-review :as sut]
   [ai.miniforge.compliance-scanner.interface :as scanner]
   [ai.miniforge.pr-lifecycle.interface :as pr-lifecycle]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} run-pr-review-reports-refused-rule-test
  (testing "a review whose scan refused a rule prints the rule, its reason and the
            failure, prints no summary, posts nothing, and returns the anomaly"
    (let [refusal (anomaly/anomaly :invalid-input
                                   "rule :std/x has :exclude-globs pattern 'vendor/{a,b'"
                                   {:rule/id :std/x})
          failed  (anomaly/anomaly :invalid-input
                                   "Scan incomplete: 1 rule(s) refused and not run"
                                   {:rules-refused [refusal]})
          posts   (atom 0)
          result  (atom nil)
          output  (with-out-str
                    (binding [*err* *out*]
                      (with-redefs [scanner/pr-review         (fn [& _] failed)
                                    pr-lifecycle/post-review! (fn [& _] (swap! posts inc))]
                        (reset! result (sut/run-pr-review! "/repo" {:base-ref  "origin/main"
                                                                    :post?     true
                                                                    :pr-number 1
                                                                    :commit-id "abc"})))))]
      (is (= failed @result))
      (is (re-find #"x: refused — rule :std/x has :exclude-globs pattern 'vendor/\{a,b'" output))
      (is (re-find #"pr-review failed: Scan incomplete: 1 rule\(s\) refused" output))
      (is (not (re-find #"policy-review:" output)))
      (is (zero? @posts)))))

(deftest ^{:stratum 0} run-pr-review-prints-each-skipped-file-test
  (testing "a file the review's scan did not read is printed after the summary"
    (let [result {:pr-review/comments      []
                  :pr-review/files-skipped [{:path "linked.clj" :reason :symlink}]
                  :pr-review/summary       {:total 0 :auto-fixable 0 :needs-review 0
                                            :files-affected 0 :rules-violated 0}}
          output (with-out-str
                   (binding [*err* *out*]
                     (with-redefs [scanner/pr-review (fn [& _] result)]
                       (sut/run-pr-review! "/repo" {:base-ref "origin/main"}))))]
      (is (re-find #"policy-review: 0 violations" output))
      (is (re-find #"Not scanned \(symlink\): linked\.clj" output)))))
