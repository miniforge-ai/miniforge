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
(ns ai.miniforge.pr-lifecycle.pr-reviews
  "A PR's submitted reviews and comments: reading them from GitHub, where
   each reviewer stands, and which comments ask for a change."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.ci-checks :as ci-checks]
   [ai.miniforge.pr-lifecycle.classifier :as classifier]
   [ai.miniforge.pr-lifecycle.gh-output :as gh-output]
   [ai.miniforge.pr-lifecycle.messages :as messages]
   [ai.miniforge.pr-lifecycle.schema :as pr-schema]
   [ai.miniforge.schema.interface :as schema]
   [cheshire.core :as json]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} review-json-fields
  "Fields requested from `gh pr view --json`. gh rejects the whole call when
   one is unknown, as it does `reviewComments`."
  "reviews,reviewDecision")

(def ^{:stratum 0} position-states
  "Review states that say where a reviewer stands. A later COMMENTED review
   leaves that as it was; a dismissal withdraws it."
  #{"APPROVED" "CHANGES_REQUESTED" "DISMISSED"})

(defn- ^{:stratum 0} normalize-review
  [review]
  {:id (:id review)
   :author (get-in review [:author :login])
   :author-association (:authorAssociation review)
   :state (:state review)
   :body (:body review)
   :submitted-at (:submittedAt review)})

(defn ^{:stratum 0} review-comments
  "The text reviewers submitted with their reviews, as comments of
   :comment/type :review in the shape `fetch-comments` gives.
   Their :comment/id is the review's GraphQL node id, a string."
  [reviews]
  (vec (for [{:keys [id author author-association body submitted-at]} reviews
             :when (not (str/blank? body))]
         {:comment/id id
          :comment/type :review
          :comment/body body
          :comment/author author
          :comment/author-association author-association
          :comment/created-at submitted-at})))

(def ^{:stratum 0} comment-endpoints
  "The REST endpoints of a PR's inline and conversation comments, each with
   the :comment/type its comments get."
  [["pulls" :review-comment] ["issues" :issue-comment]])

(defn- ^{:stratum 0} comments-command
  "gh reading every page of a comment list, printed as a JSON list of pages."
  [endpoint pr-number]
  ["gh" "api" "--paginate" "--slurp"
   (str "repos/{owner}/{repo}/" endpoint "/" pr-number "/comments?per_page=100")])

(defn- ^{:stratum 0} normalize-rest-comment
  "A REST comment as a `pr-schema/PrComment` map."
  [comment-type {:keys [id body user author_association created_at path line original_line]}]
  (cond-> {:comment/id id
           :comment/body body
           :comment/author (:login user)
           :comment/author-association author_association
           :comment/created-at created_at
           :comment/type comment-type}
    path (assoc :comment/path path)
    (or line original_line) (assoc :comment/line (or line original_line))))

(def ^{:stratum 0} requester-categories
  "Categories besides :change-request that reach a fix from a reviewer
   whose review requests changes, however the comment is worded."
  #{:question :noise})

(defn- ^{:stratum 0} parse-json
  "`output` parsed as JSON with keyword keys, in an ok result, or an error
   result when it is not JSON. Cheshire throws on bad input; this is where
   that becomes data. The strict parse reads a top-level list whole, so bad
   input cannot throw later, when a caller walks the list. The error
   describes `output` without quoting it (`gh-output/parse-failure`)."
  [output]
  (try+
    (dag/ok (json/parse-string-strict output true))
    (catch Exception e
      (gh-output/parse-failure output e))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} read-comments
  "The comments on every page of one of `comment-endpoints`, as an ok result
   of a vector, or an error result when gh fails on any page or prints no
   JSON list of pages of comments."
  [worktree-path pr-number [endpoint comment-type]]
  (let [result (ci-checks/run-gh-command (comments-command endpoint pr-number) worktree-path)
        output (:output (:data result))
        parsed (if (dag/ok? result) (parse-json output) result)
        pages (:data parsed)
        comments (when (and (sequential? pages) (every? sequential? pages))
                   (into [] (comp cat (map #(normalize-rest-comment comment-type %))) pages))]
    (cond
      (dag/err? parsed) parsed
      (and comments (every? #(schema/valid? pr-schema/PrComment %) comments)) (dag/ok comments)
      :else (gh-output/unreadable
             output (messages/system-t :review/no-comments-list)
             (gh-output/page-fault
              pages #(schema/valid? pr-schema/PrComment (normalize-rest-comment comment-type %)))))))

(defn- ^{:stratum 1} for-the-fix?
  "True when a classified comment asks for a change, or is a question or a
   remark by a login in the set `requesters`."
  [requesters {:keys [category comment]}]
  (or (= :change-request category)
      (and (contains? requesters (:comment/author comment))
           (contains? requester-categories category))))

(defn ^{:stratum 1} standing-reviews
  "Each reviewer's latest review that takes a position. Reviews with no
   :submitted-at keep the order given."
  [reviews]
  (->> reviews
       (filter (comp position-states :state))
       (sort-by (comp str :submitted-at))
       (reduce (fn [by-author review] (assoc by-author (:author review) review)) {})
       vals))

(defn- ^{:stratum 1} parse-reviews
  "`gh pr view --json` output as an ok result of {:reviews [...] :decision
   string}, or an error result when it is not that."
  [output]
  (let [parsed (parse-json output)
        data (:data parsed)
        reviews (:reviews data)]
    (cond
      (dag/err? parsed) parsed
      (sequential? reviews) (dag/ok {:reviews (mapv normalize-review reviews)
                                     :decision (:reviewDecision data)})
      :else (gh-output/unreadable
             output (messages/system-t :review/no-reviews-list)
             (if (map? data) {:reviews (gh-output/json-type reviews)} {:found (gh-output/json-type data)})))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} change-requests
  "The classified `comments` a fix should answer: those that ask for a
   change, and the questions and remarks of a login in `requesters`, whose
   review asks for changes however each comment is worded. Comments by
   `self-author`, by bots, and by people without write access who are not
   in `trusted-authors` are left out."
  [comments requesters {:keys [self-author trusted-authors]}]
  (let [requester-set (disj (set requesters) self-author)
        classified (classifier/classify-comments comments
                                                 :self-author self-author
                                                 :trusted-authors trusted-authors)]
    (filterv #(for-the-fix? requester-set %) (:all classified))))

(defn ^{:stratum 2} fetch-comments
  "Read PR `pr-number`'s inline and conversation comments, as an ok result
   of {:comments [...]}: an error result unless every page of both is read
   and parsed. `pr-poller/fetch-pr-comments` reads through this."
  [worktree-path pr-number]
  (let [results (mapv #(read-comments worktree-path pr-number %) comment-endpoints)]
    (or (first (filter dag/err? results))
        (dag/ok {:comments (into [] (mapcat :data) results)}))))

(defn ^{:stratum 2} fetch-pr-reviews
  "Read the reviews of PR `pr-number` and GitHub's decision on them."
  [worktree-path pr-number]
  (let [result (ci-checks/run-gh-command
                ["gh" "pr" "view" (str pr-number) "--json" review-json-fields]
                worktree-path)]
    (if (dag/ok? result)
      (parse-reviews (:output (:data result)))
      result)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (fetch-pr-reviews "." 2837)
  (fetch-comments "." 2837))
