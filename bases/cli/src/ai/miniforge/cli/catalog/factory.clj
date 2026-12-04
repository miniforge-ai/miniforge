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
(ns ai.miniforge.cli.catalog.factory
  "Translate one evidenced catalog mechanism into a normal SDLC run."
  (:require [babashka.fs :as fs]
            [cheshire.core :as json]
            [clojure.string :as str]
            [ai.miniforge.cli.catalog.attempt :as attempt]
            [ai.miniforge.cli.catalog.plan :as plan]
            [ai.miniforge.cli.catalog.state :as state]
            [ai.miniforge.cli.workflow-runner :as runner]
            [ai.miniforge.phase.interface :as phase]
            [ai.miniforge.release-executor.interface :as release]
            [ai.miniforge.spec-parser.interface :as spec-parser])
  (:import [java.util UUID]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} specification [config candidate record]
  (let [evidence (json/generate-string candidate {:pretty true})]
    (plan/work-spec (:template config) candidate record evidence)))

(defn ^{:stratum 0} outcome [record context publication now]
  (let [pr (get-in publication [:artifacts 0 :artifact/content])]
    (cond
      (and (:success? publication) (phase/succeeded? context) (:pr-number pr) (:commit-sha pr)
           (phase/result-succeeded? (get-in context [:execution/phase-results :review :result])))
      (assoc record :status "pr_open" :pr_number (:pr-number pr) :pr_url (:pr-url pr)
             :branch (:branch pr) :head_commit (:commit-sha pr) :factory_review_passed true :updated_at now)

      (and (phase/succeeded-or-done? context)
           (get-in context [:execution/phase-results :release :result :output :skipped]))
      (assoc record :status "tabled" :reason "factory_reported_already_satisfied" :updated_at now)

      :else (assoc record :status "failed" :reason "factory_failed" :updated_at now))))

(defn ^{:stratum 0} allowed-path? [config path]
  (and (some #(str/starts-with? path %) (:allowed-path-prefixes config))
       (not-any? #(str/starts-with? path %) (:blocked-path-prefixes config))
       (not (re-find #"(^|/)(deps|bb)\.edn$" path))
       (not (re-find #"(^|/)\." path))
       (boolean (re-find #"\.(clj|cljc|edn|md)$" path))))

(defn ^{:stratum 0} reviewed? [context]
  (and (phase/succeeded? context)
       (phase/result-succeeded? (get-in context [:execution/phase-results :review :result]))))

(defn ^{:stratum 0} restore-publication-worktree! [source prepared]
  (let [directory (str (fs/create-temp-dir {:prefix "catalog-release-"}))]
    (state/execute! source "git" "worktree" "add" "-B" (:branch prepared) directory (:commit-sha prepared))
    (state/execute! directory "git" "submodule" "update" "--init" "standards/miniforge")
    directory))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} publish! [config record context source]
  (let [prepared (get-in context [:execution/phase-results :release :result :output :release/prepared])
        directory (when (and prepared (reviewed? context)) (restore-publication-worktree! source prepared))
        paths (when directory (str/split-lines (state/execute! directory "git" "diff" "--name-only"
                                                                (:baseline_commit record) (:commit-sha prepared))))
        publish-context {:worktree-path directory :create-pr? true :base-branch (:base_branch record)
                         :provenance {:workflow (:id record) :origin (:id record)}}]
    (when (and prepared (reviewed? context) (seq paths) (every? (partial allowed-path? config) paths))
      (release/publish-release prepared publish-context))))

(defn ^{:stratum 1} planned-attempt [config candidate baseline run-url now]
  (let [id (str (UUID/randomUUID))
        preliminary (specification config candidate {:id id})
        branch (release/release-branch-name id nil (:spec/description preliminary))
        provenance {:id id :target_repo (:target-repo config) :base_branch (:source-branch config)
                    :baseline_commit baseline :branch branch :run_url run-url}]
    (attempt/attempt candidate provenance now)))

(defn ^{:stratum 1} execute! [config candidate record source-root spec-path]
  (let [raw (specification config candidate record)
        spec (assoc (spec-parser/normalize-spec raw) :spec/source-dir source-root :spec/path spec-path)
        id (UUID/fromString (:id record))]
    (runner/run-workflow-from-spec! spec {:backend :opencode :session-id id :quiet false
                                        :execution-opts {:create-pr? false}
                                        :execution-mode :local})))
