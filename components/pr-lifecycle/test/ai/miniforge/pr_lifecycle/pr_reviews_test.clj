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
(ns ai.miniforge.pr-lifecycle.pr-reviews-test
  "Reading a PR's reviews and comments from gh, and which comments a fix
   answers."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.pr-reviews :as sut]
   [babashka.process :as process]
   [cheshire.core :as json]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} gh-review
  "One review as gh 2.108's `gh pr view --json reviews` prints it."
  {:id "PRR_1" :author {:login "ann"} :authorAssociation "MEMBER" :state "CHANGES_REQUESTED"
   :body "Not yet." :submittedAt "2026-12-13T00:00:01Z" :includesCreatedEdit false
   :reactionGroups [] :commit {:oid "abc"}})

(def ^{:stratum 0} gh-comment
  "One comment as `gh api repos/{owner}/{repo}/pulls/42/comments` lists it."
  {:id 7 :user {:login "ann"} :author_association "MEMBER" :body "Please fix this bug"
   :created_at "2026-12-13T00:00:00Z" :path "src/a.clj" :line nil :original_line 7})

(defn ^{:stratum 0} comment-by
  "A comment in the shape `pr-poller/fetch-pr-comments` gives."
  [author association body]
  {:comment/id 1 :comment/type :review-comment :comment/body body :comment/author author
   :comment/author-association association :comment/created-at "2026-12-13T00:00:00Z"})

(defn ^{:stratum 0} bodies [classified]
  (mapv (comp :comment/body :comment) classified))

(defn ^{:stratum 0} recording-shell
  "A babashka.process/shell stand-in that keeps its args in atom `called`
   and answers like gh exiting `exit` after printing `out`."
  [called exit out]
  (fn [_opts & args]
    (reset! called (vec args))
    {:exit exit :out out :err "gh failed"}))

(deftest ^{:stratum 0} review-comments-test
  (testing "given reviews with and without text → one :review comment per text"
    (is (= [{:comment/id "PRR_1" :comment/type :review :comment/body "Not yet."
             :comment/author "ann" :comment/author-association "MEMBER"
             :comment/created-at "2026-12-13T00:00:01Z"}]
           (sut/review-comments [{:id "PRR_1" :author "ann" :author-association "MEMBER"
                                  :body "Not yet." :submitted-at "2026-12-13T00:00:01Z"}
                                 {:id "PRR_2" :author "bob" :author-association "MEMBER"
                                  :body " " :submitted-at "2026-12-13T00:00:02Z"}])))))

(defn ^{:stratum 0} comments-with
  "[result gh-args...] of fetch-comments for PR 42, gh answering [exit out]
   from `answers`, which is keyed by \"pulls\" and \"issues\"."
  [answers]
  (let [calls (atom [])]
    (with-redefs [process/shell (fn [_opts & args]
                                  (let [[exit out] (get answers (second (re-find #"/(pulls|issues)/" (last args))))]
                                    (swap! calls conj (vec args))
                                    {:exit exit :out out :err "gh failed"}))]
      (into [(sut/fetch-comments "/tmp" 42)] @calls))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} fetch-with
  "[result gh-args] of fetch-pr-reviews for PR 42, gh exiting `exit` after
   printing `out`."
  [exit out]
  (let [called (atom nil)]
    (with-redefs [process/shell (recording-shell called exit out)]
      [(sut/fetch-pr-reviews "/tmp" 42) @called])))

(deftest ^{:stratum 1} change-requests-test
  (let [asks (comment-by "ann" "MEMBER" "Please fix the null check")
        remark (comment-by "ann" "MEMBER" "This leaks the handle.")
        question (comment-by "ann" "MEMBER" "Why is the handle never closed?")
        approval (comment-by "ann" "MEMBER" "LGTM")
        opts {:self-author "miniforge-runner" :trusted-authors #{"dana"}}
        answered (fn [comments requesters] (bodies (sut/change-requests comments requesters opts)))]
    (testing "given a trusted request for a change → the fix answers it, not the remark or question"
      (is (= ["Please fix the null check"] (answered [asks remark question approval] []))))
    (testing "given a reviewer who requests changes → their remarks and questions too, not their approval"
      (is (= ["Please fix the null check" "This leaks the handle." "Why is the handle never closed?"]
             (answered [asks remark question approval] ["ann"]))))
    (testing "given a passer-by, a bot or miniforge's own login, even as a requester → nothing"
      (doseq [[author association] [["passer-by" "NONE"] ["renovate[bot]" "MEMBER"]
                                    ["miniforge-runner" "OWNER"]]]
        (is (= [] (answered [(comment-by author association "Please fix the null check")
                             (comment-by author association "This leaks the handle.")]
                            [author]))
            author)))
    (testing "given a login the caller trusts → its request counts whatever its association"
      (is (= ["Please fix it"] (answered [(comment-by "dana" "NONE" "Please fix it")] []))))))

(deftest ^{:stratum 1} fetch-comments-test
  (let [paged (fn [& pages] (json/generate-string pages))
        listed [0 (paged [gh-comment])]
        read-as (fn [comment-type id]
                  {:comment/id id :comment/type comment-type :comment/body "Please fix this bug"
                   :comment/author "ann" :comment/author-association "MEMBER"
                   :comment/created-at "2026-12-13T00:00:00Z" :comment/path "src/a.clj" :comment/line 7})]
    (testing "given both lists → every page of inline, then of conversation comments, each typed by its list"
      (let [[result & calls] (comments-with {"pulls" [0 (paged [gh-comment] [(assoc gh-comment :id 8)])]
                                             "issues" listed})]
        (is (= [["gh" "api" "--paginate" "--slurp" "repos/{owner}/{repo}/pulls/42/comments?per_page=100"]
                ["gh" "api" "--paginate" "--slurp" "repos/{owner}/{repo}/issues/42/comments?per_page=100"]]
               calls))
        (is (= [(read-as :review-comment 7) (read-as :review-comment 8) (read-as :issue-comment 7)]
               (:comments (:data result))))))
    (testing "given either list failing on any page, not JSON, or not pages of comments → an error result"
      (doseq [broken [[1 ""] [1 (paged [gh-comment])] [0 "<html>"] [0 "{}"] [0 "[1]"]
                      [0 "[[1"] [0 (json/generate-string [gh-comment])] [0 (paged [1])]
                      [0 (paged [{:id "x"}])]]
              answers [{"pulls" broken "issues" listed} {"pulls" listed "issues" broken}]]
        (is (dag/err? (first (comments-with answers))) (pr-str answers))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} fetch-pr-reviews-test
  (testing "given gh's answer → each review and the decision, from fields gh offers"
    (let [[result args] (fetch-with 0 (json/generate-string {:reviews [gh-review]
                                                              :reviewDecision "CHANGES_REQUESTED"}))]
      (is (= ["gh" "pr" "view" "42" "--json" "reviews,reviewDecision"] args))
      (is (= {:reviews [{:id "PRR_1" :author "ann" :author-association "MEMBER"
                         :state "CHANGES_REQUESTED" :body "Not yet."
                         :submitted-at "2026-12-13T00:00:01Z"}]
              :decision "CHANGES_REQUESTED"}
             (:data result)))))
  (testing "given gh failing, or output that is not JSON or holds no list of reviews → an error result"
    (doseq [[exit out] [[1 ""] [0 "<html>"] [0 "{}"] [0 "[1]"] [0 "[1"] [0 "{\"reviews\": {}}"]]]
      (is (dag/err? (first (fetch-with exit out))) out))))
