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
(ns ai.miniforge.cli.main.commands.pr-policy-respond-test
  "`pr policy-respond` reads every comment of the PR before it responds:
   when gh cannot read one of the PR's two comment lists, the fetch step
   stops the command with its fetch error instead of passing on the
   comments it did read."
  (:require
   [ai.miniforge.cli.main.commands.pr-policy-respond :as sut]
   [ai.miniforge.cli.main.display :as display]
   [babashka.process :as process]
   [cheshire.core :as json]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} fetch-step
  "The ctx after the fetch step for PR 7. gh reads the PR's inline comments,
   one comment, and its conversation comments, none, when `conversation?`;
   any other gh call fails."
  [conversation?]
  (with-redefs [display/print-info (fn [_])
                process/shell
                (fn [_opts & args]
                  (case (second (re-find #"/(pulls|issues)/" (last args)))
                    "pulls"  {:exit 0 :err "" :out (json/generate-string
                                                    [[{:id 1 :body "fix" :user {:login "policy[bot]"}
                                                       :author_association "NONE"
                                                       :created_at "2026-10-01T00:00:00Z"}]])}
                    "issues" (if conversation?
                               {:exit 0 :err "" :out "[[]]"}
                               {:exit 1 :out "" :err "rate limited"})
                    {:exit 1 :out "" :err "unexpected gh call"}))]
    (#'sut/pr-policy-fetch-comments! {:cwd "/tmp/repo" :number 7 :branch "feat/x"})))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-fetch-step-stops-on-an-unread-comment-list
  (testing "given both comment lists read → the comments, and no error"
    (let [ctx (fetch-step true)]
      (is (= [1] (mapv :comment/id (:comments ctx))))
      (is (nil? (:error ctx)))))
  (testing "given the conversation comments unread → the fetch error, not the inline comment alone"
    (let [ctx (fetch-step false)]
      (is (= {:kind :fetch-failed :n 7} (:error ctx)))
      (is (nil? (:comments ctx))))))
