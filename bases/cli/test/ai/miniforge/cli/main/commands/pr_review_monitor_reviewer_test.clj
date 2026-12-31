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
(ns ai.miniforge.cli.main.commands.pr-review-monitor-reviewer-test
  "Which login's reviews `pr review-monitor` counts as its own: the
   `--reviewer` login, else the gh login, else none and the command exits
   1. Kept out of pr-review-test, whose fixtures make a rule directory
   and a git repository that this test does not need."
  (:require
   [ai.miniforge.cli.main.commands.pr-review :as pr-review]
   [ai.miniforge.cli.main.commands.pr-review-monitor :as monitor]
   [ai.miniforge.cli.main.commands.pr-review-monitor.base-ref :as pr-base]
   [ai.miniforge.cli.main.commands.shared :as shared]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.interface :as pr-lifecycle]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-review-monitor-counts-the-reviews-of-the-login-it-posts-as
  (let [run (fn [opts gh-login]
              (let [logins (atom []) exits (atom []) lists (atom 0) reviews (atom 0)
                    output (with-out-str
                             (binding [*err* *out*]
                               (with-redefs [shared/exit!                        #(swap! exits conj %)
                                             pr-review/no-pack-standards-refusal (constantly nil)
                                             pr-lifecycle/current-github-login   (fn [_] gh-login)
                                             ;; A review starts with the base-ref lookup:
                                             ;; counted, and nil so no gh runs.
                                             pr-base/gh-pr-base-ref              (fn [& _] (swap! reviews inc) nil)
                                             pr-lifecycle/poll-open-prs
                                             (fn [& _]
                                               (swap! lists inc)
                                               (dag/ok {:prs [{:pr/number 7 :pr/sha "abc1234"}]}))
                                             pr-lifecycle/existing-review-shas
                                             (fn [_ _ reviewer]
                                               (swap! logins conj reviewer)
                                               (dag/ok #{"abc1234"}))]
                                 (monitor/pr-review-monitor-cmd (merge {:repo "." :author "me"} opts)))))]
                {:logins @logins :exits @exits :lists @lists :reviews @reviews :output output}))]
    (testing "given --reviewer → the reviews of that login count, not those of the gh login, and the reviewed head is not reviewed again"
      (let [{:keys [logins reviews]} (run {:reviewer "miniforge[bot]"} "someone")]
        (is (= ["miniforge[bot]"] logins))
        (is (zero? reviews))))
    (testing "given no --reviewer → the reviews of the login gh is authenticated as count, and the reviewed head is not reviewed again"
      (let [{:keys [logins reviews]} (run {} "someone")]
        (is (= ["someone"] logins))
        (is (zero? reviews))))
    (testing "given no --reviewer and no gh login → exits 1 naming --reviewer, before listing any PR"
      (let [{:keys [exits lists output]} (run {} nil)]
        (is (= [1] exits))
        (is (zero? lists))
        (is (re-find #"--reviewer <login>" output))))))
