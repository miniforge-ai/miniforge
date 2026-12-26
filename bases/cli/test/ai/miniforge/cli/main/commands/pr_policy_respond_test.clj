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
  "The steps of `pr policy-respond` before it answers a comment: which PRs
   it refuses, what it checks out, and that a comment list gh cannot read
   stops it. `pr-checkout` has its own tests."
  (:require
   [ai.miniforge.cli.main.commands.pr-checkout :as pr-checkout]
   [ai.miniforge.cli.main.commands.pr-policy-respond :as sut]
   [ai.miniforge.cli.main.display :as display]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.interface :as pr-lifecycle]
   [babashka.process :as process]
   [cheshire.core :as json]
   [clojure.string :as str]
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

(defn- ^{:stratum 0} head
  "The PR's head as gh gives it, in a fork or not."
  [fork?]
  {:branch "feature" :commit "abc" :fork? fork?})

(defn- ^{:stratum 0} policy-respond
  "Run `pr policy-respond` on PR 7 when gh gives its `head`, and the
   checkout works or not (`checked-out?`). Returns the arguments of each
   checkout and each response, and the errors printed."
  [head checked-out?]
  (let [seen  (atom {:checkouts [] :responses [] :errors []})
        note! (fn [k v] (swap! seen update k conj v))]
    (with-redefs [pr-checkout/gh-pr-head             (fn [_dir _pr] head)
                  pr-checkout/checkout-pr!           (fn [& call] (note! :checkouts call) (when checked-out? "feature"))
                  pr-lifecycle/fetch-pr-comments     (fn [_dir _number] (dag/ok {:comments []}))
                  pr-lifecycle/respond-to-policy-comments! (fn [& call] (note! :responses call) (dag/ok {}))
                  display/print-info                 (fn [_text])
                  display/print-error                (fn [text] (note! :errors text) nil)]
      (sut/pr-policy-respond-cmd {:url "https://github.com/o/r/pull/7"}))
    @seen))

(deftest ^{:stratum 0} test-a-step-that-throws-ends-in-its-message
  (testing "given a step that throws → its message, not a stack trace"
    (doseq [thrown [(ex-info "gh went away" {:exit 1}) (java.io.IOException. "gh went away")]]
      (let [errors (atom [])]
        (with-redefs [pr-checkout/gh-pr-head (fn [_dir _pr] (throw thrown))
                      display/print-error    (fn [text] (swap! errors conj text) nil)]
          (sut/pr-policy-respond-cmd {:url "https://github.com/o/r/pull/7"}))
        (is (= 1 (count @errors)))
        (is (str/includes? (first @errors) "gh went away"))))))

(defn- ^{:stratum 0} summary
  "The summary line printed for PR 7 when the response gives COMMIT-SHA."
  [commit-sha]
  (let [lines (atom [])]
    (with-redefs [display/print-info (fn [text] (swap! lines conj text) nil)]
      (#'sut/print-summary! 7 (dag/ok {:commit-sha commit-sha})))
    (first @lines)))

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

(deftest ^{:stratum 1} test-a-pr-that-may-be-a-fork-s-is-not-checked-out
  (doseq [[given answer says] [["a fork's PR" (head true) "comes from a fork"] ["gh fails" nil "could not tell"]]]
    (testing (str "given " given " → a refusal, and nothing is checked out")
      (let [{:keys [checkouts responses errors]} (policy-respond answer true)]
        (is (= [[] []] [checkouts responses]))
        (is (= 1 (count errors)))
        (is (str/includes? (first errors) says))))))

(deftest ^{:stratum 1} test-pr-checkout-checks-out-the-pr
  (let [here   (System/getProperty "user.dir")
        target [here {:owner "o" :repo "r" :number 7} (head false)]]
    (testing "given a PR of this repository → its branch is checked out, then its comments are answered"
      (is (= {:checkouts [target] :responses [[here 7 []]] :errors []}
             (policy-respond (head false) true))))
    (testing "given a checkout that fails → the error, and no comment is answered"
      (is (= {:checkouts [target] :responses [] :errors ["pr policy-respond: failed to check out PR #7"]}
             (policy-respond (head false) false))))))

(deftest ^{:stratum 1} test-the-summary-names-the-commit
  (testing "given a commit SHA → the summary holds it"
    (is (str/includes? (summary "abc123") "commit=abc123")))
  (testing "given no commit SHA, or one that is not a string → a dash"
    (doseq [commit-sha [nil false :abc123 42]]
      (is (str/includes? (summary commit-sha) "commit=—")))))
