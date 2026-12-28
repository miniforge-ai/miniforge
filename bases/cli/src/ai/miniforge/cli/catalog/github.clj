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
(ns ai.miniforge.cli.catalog.github
  "GitHub observations and merge gates for one owned improvement PR."
  (:require [cheshire.core :as json]
            [babashka.process :as process]
            [clojure.string :as str]
            [ai.miniforge.cli.catalog.state :as state]
            [ai.miniforge.cli.catalog.attempt :as attempt]
            [ai.miniforge.pr-lifecycle.interface :as lifecycle]
            [ai.miniforge.release-executor.interface :as release])
  (:import [java.util UUID]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} pr-fields
  "Producer fields needed for immutable ownership, review, and CI checks."
  "number,url,state,headRefName,baseRefName,headRefOid,headRepository,mergeCommit,mergeStateStatus,reviewDecision,reviews,statusCheckRollup")

(def ^{:stratum 0} threads-query
  "Read the bounded review-thread set; a larger response is held for review."
  "query($owner:String!,$repo:String!,$number:Int!){repository(owner:$owner,name:$repo){pullRequest(number:$number){reviewThreads(first:100){nodes{isResolved}pageInfo{hasNextPage}}}}}")

(defn ^{:stratum 0} current-copilot-review [pr]
  (last (filter #(and (= "copilot-pull-request-reviewer" (get-in % [:author :login]))
                      (= (:headRefOid pr) (get-in % [:commit :oid]))
                      (= "COMMENTED" (:state %))) (:reviews pr))))

(defn ^{:stratum 0} green? [required pr]
  (let [passed (filter #(= "SUCCESS" (:conclusion %)) (:statusCheckRollup pr))
        names (set (map :name passed))]
    (every? names required)))

(defn ^{:stratum 0} no-open-threads? [threads]
  (and (map? threads) (vector? (:nodes threads))
       (false? (get-in threads [:pageInfo :hasNextPage]))
       (every? :isResolved (:nodes threads))))

(defn ^{:stratum 0} in-repository [config operation]
  (binding [process/*defaults* (-> process/*defaults*
                                   (assoc :env (release/local-git-env))
                                   (update :extra-env #(assoc (release/without-repository-env %) "GH_REPO" (:target-repo config)
                                                              "GH_HOST" state/github-host)))]
    (operation)))

(defn ^{:stratum 0} request-review! [directory config record]
  (state/execute! directory "gh" "api" "--method" "POST"
                  (str "repos/" (:target-repo config) "/pulls/" (:pr_number record) "/requested_reviewers")
                  "-f" "reviewers[]=copilot-pull-request-reviewer[bot]" "--silent"))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} merge! [directory config record]
  (state/verify-source! directory config)
  (in-repository config #(lifecycle/attempt-merge directory (:pr_number record) (:merge-policy config)
                                                  {:run-id (UUID/fromString (:id record))
                                                   :expected-head-sha (:head_commit record)})))

(defn ^{:stratum 1} current-copilot-review? [pr]
  (some? (current-copilot-review pr)))

(defn ^{:stratum 1} current-copilot-approval? [config pr]
  (let [body (:body (current-copilot-review pr))
        heading (first (filter #(str/starts-with? % "### ") (str/split-lines (or body ""))))]
    (and (string? (:copilot-approval-marker config)) (= (:copilot-approval-marker config) heading))))

(defn ^{:stratum 1} read-pr [directory config record]
  (let [pr (json/parse-string (state/execute! directory "gh" "pr" "view" (str (:pr_number record))
                                              "--repo" (:target-repo config) "--json" pr-fields) true)
        repo (state/execute! directory "gh" "api" (str "repos/" (:target-repo config) "/pulls/" (:number pr))
                             "--jq" ".base.repo.full_name")]
    (assoc pr :repository {:nameWithOwner repo})))

(defn ^{:stratum 1} threads [directory config number]
  (let [[owner repo] (str/split (:target-repo config) #"/")
        body (state/execute! directory "gh" "api" "graphql" "-f" (str "query=" threads-query)
                             "-f" (str "owner=" owner) "-f" (str "repo=" repo)
                             "-F" (str "number=" number))]
    (get-in (json/parse-string body true) [:data :repository :pullRequest :reviewThreads])))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} merge-ready? [config record pr review-threads]
  (and (attempt/matching-pr? record pr)
       (= "OPEN" (:state pr))
       (= (:head_commit record) (:headRefOid pr))
       (true? (:factory_review_passed record))
       (true? (:experiment_passed record))
       (not= "CHANGES_REQUESTED" (:reviewDecision pr))
       (green? (:required-checks config) pr)
       (current-copilot-approval? config pr)
       (no-open-threads? review-threads)))

(defn ^{:stratum 2} find-pr [directory config branch]
  (when-let [pr (first (json/parse-string (state/execute! directory "gh" "pr" "list" "--repo" (:target-repo config)
                                                          "--head" branch "--state" "all" "--json" "number" "--limit" "1") true))]
    (read-pr directory config {:pr_number (:number pr)})))
