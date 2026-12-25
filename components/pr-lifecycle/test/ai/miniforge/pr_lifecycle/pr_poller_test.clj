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
(ns ai.miniforge.pr-lifecycle.pr-poller-test
  (:require
   [ai.miniforge.pr-lifecycle.pr-poller :as sut]
   [ai.miniforge.dag-executor.interface :as dag]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} current-github-login-test
  (testing "returns the trimmed login on success"
    (with-redefs [sut/run-gh (fn [_args _wt] (dag/ok {:output "  octocat\n"}))]
      (is (= "octocat" (sut/current-github-login "/tmp/repo")))))
  (testing "returns nil when gh errors (e.g. unauthenticated)"
    (with-redefs [sut/run-gh (fn [_args _wt] (dag/err :gh-command-failed "not logged in"))]
      (is (nil? (sut/current-github-login "/tmp/repo")))))
  (testing "returns nil on blank output"
    (with-redefs [sut/run-gh (fn [_args _wt] (dag/ok {:output "   "}))]
      (is (nil? (sut/current-github-login "/tmp/repo"))))))

(deftest ^{:stratum 0} parse-gh-comments-test
  (testing "normalizes review comments with file context"
    (let [comments (#'sut/parse-gh-comments
                    "[{\"id\":1,\"body\":\"Please fix\",\"created_at\":\"2026-04-01T12:00:00Z\",\"path\":\"src/core.clj\",\"line\":42,\"user\":{\"login\":\"reviewer\"},\"author_association\":\"MEMBER\"}]"
                    :review-comment)]
      (is (= 1 (count comments)))
      (is (= :review-comment (:comment/type (first comments))))
      (is (= "src/core.clj" (:comment/path (first comments))))
      (is (= 42 (:comment/line (first comments))))
      (is (= "MEMBER" (:comment/author-association (first comments)))))))

(deftest ^{:stratum 0} comments-since-test
  (testing "returns comments strictly newer than the watermark"
    (let [comments [{:comment/created-at "2026-04-01T12:00:00Z" :comment/id 1}
                    {:comment/created-at "2026-04-01T12:05:00Z" :comment/id 2}]]
      (is (= [2]
             (mapv :comment/id
                   (sut/comments-since comments "2026-04-01T12:00:00Z")))))))

;------------------------------------------------------------------------------ Layer 2

(def ^:private open-pr-json
  "{\"number\":1,\"url\":\"https://github.com/test/repo/pull/1\",\"title\":\"Feature\",\"headRefName\":\"feat\",\"headRefOid\":\"abc123\",\"updatedAt\":\"2026-12-01T00:00:00Z\",\"state\":\"OPEN\"}")

(def ^:private closed-pr-json
  "{\"number\":2,\"url\":\"https://github.com/test/repo/pull/2\",\"title\":\"Merged\",\"headRefName\":\"old-feat\",\"headRefOid\":\"def456\",\"updatedAt\":\"2026-11-01T00:00:00Z\",\"state\":\"CLOSED\"}")

(def ^:private merged-pr-json
  "{\"number\":5,\"url\":\"https://github.com/test/repo/pull/5\",\"title\":\"Old work\",\"headRefName\":\"old-work\",\"headRefOid\":\"aaa000\",\"updatedAt\":\"2026-10-01T00:00:00Z\",\"state\":\"MERGED\"}")

(deftest ^{:stratum 2} poll-prs-open-and-closed-test
  (testing "returns only the open PR when given a mix of open and closed"
    (let [responses {"1" open-pr-json "2" closed-pr-json}]
      (with-redefs [sut/run-gh (fn [args _wt]
                                 ;; args shape: ["gh" "pr" "view" "<number>" "--json" fields]
                                 (dag/ok {:output (get responses (nth args 3))}))]
        (let [result (sut/poll-prs "/tmp/repo" #{1 2})]
          (is (dag/ok? result))
          (is (= 1 (count (:prs (:data result)))))
          (is (= 1 (:pr/number (first (:prs (:data result)))))))))))

(deftest ^{:stratum 2} poll-prs-all-closed-test
  (testing "returns empty :prs vector when all PRs are closed or merged"
    (with-redefs [sut/run-gh (fn [_args _wt] (dag/ok {:output merged-pr-json}))]
      (let [result (sut/poll-prs "/tmp/repo" #{5})]
        (is (dag/ok? result))
        (is (= [] (:prs (:data result))))))))

(deftest ^{:stratum 2} poll-prs-gh-failure-test
  (testing "returns the gh error unchanged when any single gh call fails"
    (let [gh-err (dag/err :gh-command-failed "PR not found" {:exit-code 1})]
      (with-redefs [sut/run-gh (fn [_args _wt] gh-err)]
        (let [result (sut/poll-prs "/tmp/repo" #{42})]
          (is (dag/err? result))
          (is (= gh-err result)))))))

(deftest ^{:stratum 2} poll-prs-empty-set-test
  (testing "returns empty :prs vector without calling gh for an empty set"
    (let [calls (atom 0)]
      (with-redefs [sut/run-gh (fn [_args _wt] (swap! calls inc) (dag/ok {:output ""}))]
        (let [result (sut/poll-prs "/tmp/repo" #{})]
          (is (dag/ok? result))
          (is (= [] (:prs (:data result))))
          (is (zero? @calls) "run-gh must not be called for an empty pr-numbers set"))))))
