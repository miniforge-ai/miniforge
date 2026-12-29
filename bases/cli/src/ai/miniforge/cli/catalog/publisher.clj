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
(ns ai.miniforge.cli.catalog.publisher
  "Publish a worker bundle as data in a fresh trusted job; never run candidate code."
  (:require [clojure.string :as str]
            [ai.miniforge.cli.catalog.factory :as factory]
            [ai.miniforge.cli.catalog.github :as github]
            [ai.miniforge.cli.catalog.publication :as publication]
            [ai.miniforge.cli.catalog.runtime :as runtime]
            [ai.miniforge.cli.catalog.state :as state]
            [ai.miniforge.release-executor.interface :as release]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} import! [source record prepared bundle]
  (state/checked [:map [:branch [:= (:branch record)]] [:base-branch [:= (:base_branch record)]]
                  [:commit-sha [:re #"[a-f0-9]{40}"]] [:release-meta :map] [:code-artifacts [:vector :map]]] prepared)
  (state/execute! source "git" "fetch" "origin" (:baseline_commit record))
  (state/execute! source "git" "fetch" "--no-tags" bundle "HEAD")
  (state/checked [:= (:commit-sha prepared)] (state/execute! source "git" "rev-parse" "FETCH_HEAD"))
  (state/checked [:= [(:commit-sha prepared) (:baseline_commit record)]]
                 (str/split (state/execute! source "git" "rev-list" "--parents" "-n" "1" (:commit-sha prepared)) #"\s+")))

(defn ^{:stratum 0} signed-preparation! [directory record prepared]
  ;; Resolve bb.edn in the trusted source checkout. The worker tree is only a data argument.
  (let [signed (state/execute! "." "bb" "catalog:sign" directory "candidate"
                               (:baseline_commit record) (:commit-sha prepared) (or (:signed_head record) ""))]
    (assoc prepared :commit-sha (state/checked [:re #"[a-f0-9]{40}"] signed))))

(defn ^{:stratum 0} remote-publication! [config record directory prepared]
  (state/verify-source! directory config)
  (github/in-repository config
                        #(release/publish-committed-release prepared
                                                            {:worktree-path directory :create-pr? true :base-branch (:base_branch record)
                                                             :target-repository (str state/github-host "/" (:target-repo config))
                                                             :provenance {:workflow (:id record) :origin (:id record)}})))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} publish! [config source record result bundle checkpoint!]
  (let [uncertain? (volatile! (= "publication_pending_reconciliation" (:reason record)))]
    (try
      (state/verify-source! source config)
      (when result
        (state/checked [:map [:schema_version [:= 1]] [:id [:= (:id record)]]
                        [:status [:enum "prepared" "failed" "tabled"]]] result))
      (let [outcome
            (if (= "prepared" (:status result))
              (let [_ (state/checked [:= true] (:factory_review_passed result))
                    prepared (select-keys (:prepared result) [:branch :base-branch :commit-sha :release-meta
                                                              :code-artifacts :write-metrics :workflow-data
                                                              :codex-answers :codex-answer-log])
                    _ (import! source record prepared bundle)
                    context {:execution/status :completed
                             :execution/phase-results {:review {:result {:status :success}}}}
                    published (publication/with-checkout! config record prepared source
                                (fn [directory prepared]
                                  (let [signed (signed-preparation! directory record prepared)]
                                    (checkpoint! (:commit-sha signed))
                                    (vreset! uncertain? true)
                                    (remote-publication! config record directory signed))))]
                (factory/outcome record context published (runtime/now)))
              (assoc record :status (if (= "tabled" (:status result)) "tabled" "failed")
                     :reason (if (= "factory_reported_already_satisfied" (:reason result))
                               "factory_reported_already_satisfied" "implementation_job_failed")
                     :updated_at (runtime/now)))]
        (if (= "pr_open" (:status outcome)) outcome
            (runtime/publication-failed! config source
                                         (cond-> outcome @uncertain? (assoc :status "running" :publication_error (:reason outcome)
                                                                            :reason "publication_pending_reconciliation")))))
      (catch Exception error
        (runtime/execution-failed! config source record error (if @uncertain? "running" "failed"))))))
