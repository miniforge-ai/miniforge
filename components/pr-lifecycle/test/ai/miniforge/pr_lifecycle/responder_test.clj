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
(ns ai.miniforge.pr-lifecycle.responder-test
  "Unit tests for PR comment responder.
   Tests URL parsing, comment filtering, spec generation, and orchestration
   logic. Does NOT test GitHub API calls or git operations."
  (:require
   [clojure.test :refer [deftest testing is]]
   [clojure.string :as str]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.github :as github]
   [ai.miniforge.pr-lifecycle.pr-poller :as poller]
   [ai.miniforge.pr-lifecycle.responder :as responder]
   [ai.miniforge.pr-lifecycle.responder-comments :as review-comments]
   [ai.miniforge.pr-lifecycle.responder-fix :as comment-fix]
   [babashka.process :as process]))

;------------------------------------------------------------------------------ Layer 0

;; PR URL parsing
(deftest ^{:stratum 0} parse-pr-url-test
  (testing "parses standard GitHub PR URL"
    (let [result (responder/parse-pr-url "https://github.com/miniforge-ai/miniforge/pull/483")]
      (is (= "miniforge-ai" (:owner result)))
      (is (= "miniforge" (:repo result)))
      (is (= 483 (:number result)))))

  (testing "parses URL with trailing path"
    (let [result (responder/parse-pr-url "https://github.com/org/repo/pull/42/files")]
      (is (= 42 (:number result)))))

  (testing "returns nil for non-PR URL"
    (is (nil? (responder/parse-pr-url "https://github.com/org/repo")))
    (is (nil? (responder/parse-pr-url "not a url")))
    (is (nil? (responder/parse-pr-url nil)))))

;; Comment filtering
(def ^{:stratum 0} review-comment
  {:comment/id 123
   :comment/body "Extract this function"
   :comment/author "reviewer"
   :comment/author-association "MEMBER"
   :comment/path "src/foo.clj"
   :comment/line 42
   :comment/type :review-comment})

(defn- ^{:stratum 0} gh-pr-diff-fails
  "Stand-in for `process/sh`, whose only caller on this path is the PR diff
   fetch. It answers as a failed `gh pr diff`, so these tests start no process."
  [& _args]
  {:exit 1 :out "" :err "gh pr diff is stubbed in this test"})

(def ^{:stratum 0} bot-comment
  {:comment/id 456
   :comment/body "CI passed"
   :comment/author "github-actions[bot]"
   :comment/path "src/foo.clj"
   :comment/type :review-comment})

(def ^{:stratum 0} issue-comment
  {:comment/id 789
   :comment/body "General feedback"
   :comment/author "reviewer"
   :comment/type :issue-comment})

;; Fix spec generation
(deftest ^{:stratum 0} build-fix-spec-test
  (testing "generates valid workflow spec with context"
    (let [group {:path "src/foo.clj"
                 :description "Extract this function"
                 :comment-ids [123]}
          context {:diff "diff content" :files [{:path "src/foo.clj" :content "(ns foo)"}]}
          spec (comment-fix/build-fix-spec group context)]
      (is (= :comment-fix (:workflow/type spec)))
      (is (= :fix (get-in spec [:spec/intent :type])))
      (is (= ["src/foo.clj"] (get-in spec [:spec/intent :scope])))
      (is (str/includes? (:spec/description spec) "Extract this function"))
      (is (= [{:path "src/foo.clj" :content "(ns foo)"}] (:task/existing-files spec)))
      (is (str/includes? (:spec/description spec) "diff content"))))

  (testing "spec without matching file content omits existing-files"
    (let [group {:path "src/bar.clj" :description "fix" :comment-ids [1]}
          spec (comment-fix/build-fix-spec group {:diff nil :files []})]
      (is (nil? (:task/existing-files spec))))))

;; Orchestration
(deftest ^{:stratum 0} respond-to-comments-no-comments-test
  (testing "returns clean result when no comments found"
    (with-redefs [poller/fetch-pr-comments
                  (fn [_ _] (dag/ok {:comments []}))]
      (let [result (responder/respond-to-comments!
                    "https://github.com/org/repo/pull/1"
                    "/tmp/worktree"
                    (fn [_ _] {})
                    (fn [] true)
                    {})]
        (is (= 0 (:comments-found result)))
        (is (= 0 (:files-processed result)))
        (is (false? (:pushed? result)))))))

(deftest ^{:stratum 0} respond-to-comments-invalid-url-test
  (testing "returns anomaly on unparseable PR URL"
    (let [result (responder/respond-to-comments! "not-a-url" "/tmp" (fn [_ _] {}) (fn [] true) {})]
      (is (anomaly/anomaly? result))
      (is (= :invalid-input (:anomaly/type result))))))

(deftest ^{:stratum 0} respond-to-comments-fetch-failure-test
  (testing "returns fetch anomaly without running fixes or pushing"
    (let [fix-called? (atom false)
          push-called? (atom false)]
      (with-redefs [poller/fetch-pr-comments
                    (fn [_ _] (dag/err :network "down"))]
        (let [result (responder/respond-to-comments!
                      "https://github.com/org/repo/pull/1"
                      "/tmp/worktree"
                      (fn [& _]
                        (reset! fix-called? true)
                        {})
                      (fn []
                        (reset! push-called? true)
                        true)
                      {})]
          (is (anomaly/anomaly? result))
          (is (= :fault (:anomaly/type result)))
          (is (false? @fix-called?))
          (is (false? @push-called?)))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} filter-actionable-comments-test
  (testing "keeps human review comments"
    (let [result (review-comments/filter-actionable-comments [review-comment])]
      (is (= 1 (count result)))))

  (testing "filters bot comments"
    (let [result (review-comments/filter-actionable-comments [review-comment bot-comment])]
      (is (= 1 (count result)))
      (is (= "reviewer" (:comment/author (first result))))))

  (testing "filters issue comments (not inline review)"
    (let [result (review-comments/filter-actionable-comments [review-comment issue-comment])]
      (is (= 1 (count result)))))

  (testing "returns empty for no actionable comments"
    (is (empty? (review-comments/filter-actionable-comments [bot-comment issue-comment]))))

  (testing "drops review comments from authors without write-level association"
    (let [stranger (assoc review-comment :comment/author "mallory"
                          :comment/author-association "NONE")
          unknown  (dissoc review-comment :comment/author-association)]
      (is (= ["reviewer"]
             (mapv :comment/author
                   (review-comments/filter-actionable-comments [stranger review-comment unknown])))))))

;; Comment grouping
(def ^{:stratum 1} comment-on-bar
  (assoc review-comment :comment/id 124 :comment/path "src/bar.clj"))

(def ^{:stratum 1} second-comment-on-foo
  (assoc review-comment :comment/id 125 :comment/body "Also fix this"))

(deftest ^{:stratum 1} respond-to-comments-comments-without-file-groups-test
  (testing "counts actionable comments even when no file groups are processable"
    (with-redefs [poller/fetch-pr-comments
                  (fn [_ _] (dag/ok {:comments [(dissoc review-comment :comment/path)]}))]
      (let [result (responder/respond-to-comments!
                    "https://github.com/org/repo/pull/1"
                    "/tmp/worktree"
                    (fn [_ _] {})
                    (fn [] true)
                    {})]
        (is (= 1 (:comments-found result)))
        (is (= 0 (:files-processed result)))
        (is (false? (:pushed? result)))))))

(deftest ^{:stratum 1} respond-to-comments-with-comments-test
  (testing "processes comments, runs fix, and reports results"
    (let [fix-calls (atom [])]
      (with-redefs [process/sh gh-pr-diff-fails
                    poller/fetch-pr-comments
                    (fn [_ _] (dag/ok {:comments [review-comment]}))
                    github/reply-to-comment
                    (fn [_ _ _ _] (dag/ok {:reply-id 1}))
                    github/get-thread-id
                    (fn [_ _ _] (dag/ok {:thread-id "PRRT_123"}))
                    github/resolve-conversation
                    (fn [_ _] (dag/ok {:resolved true}))]
        (let [result (responder/respond-to-comments!
                      "https://github.com/org/repo/pull/1"
                      "/tmp/worktree"
                      (fn [spec _opts]
                        (swap! fix-calls conj spec)
                        {:execution/status :completed})
                      (fn [] true)
                      {})]
          (is (= 1 (:comments-found result)))
          (is (= 1 (:files-processed result)))
          (is (= 1 (count @fix-calls)))
          (is (true? (:pushed? result)))
          (is (true? (get-in result [:fixes 0 :succeeded?])))
          (is (true? (get-in result [:fixes 0 :replied?])))
          (is (true? (get-in result [:fixes 0 :resolved?]))))))))

(deftest ^{:stratum 1} respond-to-comments-fix-failure-test
  (testing "reports failure and skips reply when fix fails"
    (with-redefs [process/sh gh-pr-diff-fails
                  poller/fetch-pr-comments
                  (fn [_ _] (dag/ok {:comments [review-comment]}))]
      (let [result (responder/respond-to-comments!
                    "https://github.com/org/repo/pull/1"
                    "/tmp/worktree"
                    (fn [_ _] {:execution/status :failed :error "compile error"})
                    (fn [] true)
                    {})]
        (is (= 1 (:comments-found result)))
        (is (false? (get-in result [:fixes 0 :succeeded?])))
        (is (nil? (get-in result [:fixes 0 :replied?])))
        (is (false? (:pushed? result)))))))

(deftest ^{:stratum 1} respond-to-comments-cancelled-fix-test
  (testing "a fix run the operator cancelled is no fix: no reply, no push"
    (with-redefs [process/sh gh-pr-diff-fails
                  poller/fetch-pr-comments
                  (fn [_ _] (dag/ok {:comments [review-comment]}))
                  github/reply-to-comment
                  (fn [_ _ _ _] (dag/ok {:reply-id 1}))
                  github/get-thread-id
                  (fn [_ _ _] (dag/ok {:thread-id "PRRT_123"}))
                  github/resolve-conversation
                  (fn [_ _] (dag/ok {:resolved true}))]
      (let [result (responder/respond-to-comments!
                    "https://github.com/org/repo/pull/1"
                    "/tmp/worktree"
                    (fn [_ _] {:execution/status :cancelled})
                    (fn [] true)
                    {})]
        (is (false? (get-in result [:fixes 0 :succeeded?])))
        (is (nil? (get-in result [:fixes 0 :replied?])))
        (is (false? (:pushed? result)))))))

(deftest ^{:stratum 1} respond-to-comments-partial-success-test
  (testing "treats DAG partial success (failed status but PRs produced) as success"
    (with-redefs [process/sh gh-pr-diff-fails
                  poller/fetch-pr-comments
                  (fn [_ _] (dag/ok {:comments [review-comment]}))
                  github/reply-to-comment
                  (fn [_ _ _ _] (dag/ok {:reply-id 1}))
                  github/get-thread-id
                  (fn [_ _ _] (dag/ok {:thread-id "PRRT_123"}))
                  github/resolve-conversation
                  (fn [_ _] (dag/ok {:resolved true}))]
      (let [result (responder/respond-to-comments!
                    "https://github.com/org/repo/pull/1"
                    "/tmp/worktree"
                    (fn [_ _] {:execution/status :failed
                               :execution/dag-result {:pr-infos [{:pr-number 491}]}})
                    (fn [] true)
                    {})]
        (is (true? (get-in result [:fixes 0 :succeeded?])))
        (is (true? (get-in result [:fixes 0 :replied?])))
        (is (true? (:pushed? result)))))))

(deftest ^{:stratum 1} respond-to-comments-cancelled-dag-with-prs-test
  (testing "a cancelled DAG that opened PRs for completed tasks is a partial fix, as a failed one is"
    (with-redefs [process/sh gh-pr-diff-fails
                  poller/fetch-pr-comments
                  (fn [_ _] (dag/ok {:comments [review-comment]}))
                  github/reply-to-comment
                  (fn [_ _ _ _] (dag/ok {:reply-id 1}))
                  github/get-thread-id
                  (fn [_ _ _] (dag/ok {:thread-id "PRRT_123"}))
                  github/resolve-conversation
                  (fn [_ _] (dag/ok {:resolved true}))]
      (let [result (responder/respond-to-comments!
                    "https://github.com/org/repo/pull/1"
                    "/tmp/worktree"
                    (fn [_ _] {:execution/status :cancelled
                               :execution/dag-result {:pr-infos [{:pr-number 491}]}})
                    (fn [] true)
                    {})]
        (is (true? (get-in result [:fixes 0 :succeeded?])))
        (is (true? (:pushed? result)))))))

(deftest ^{:stratum 1} respond-to-comments-total-failure-test
  (testing "treats DAG failure with no PRs as failure"
    (with-redefs [process/sh gh-pr-diff-fails
                  poller/fetch-pr-comments
                  (fn [_ _] (dag/ok {:comments [review-comment]}))]
      (let [result (responder/respond-to-comments!
                    "https://github.com/org/repo/pull/1"
                    "/tmp/worktree"
                    (fn [_ _] {:execution/status :failed
                               :execution/dag-result {:pr-infos []}})
                    (fn [] true)
                    {})]
        (is (false? (get-in result [:fixes 0 :succeeded?])))
        (is (false? (:pushed? result)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} group-comments-by-file-test
  (testing "groups comments by path"
    (let [groups (review-comments/group-comments-by-file
                  [review-comment comment-on-bar second-comment-on-foo])]
      (is (= 2 (count groups)))
      (let [foo-group (first (filter #(= "src/foo.clj" (:path %)) groups))]
        (is (= 2 (count (:comment-ids foo-group))))
        (is (= #{123 125} (set (:comment-ids foo-group)))))))

  (testing "skips comments without path"
    (let [no-path (dissoc review-comment :comment/path)
          groups (review-comments/group-comments-by-file [no-path])]
      (is (empty? groups)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.pr-lifecycle.responder-test)

  :leave-this-here)
