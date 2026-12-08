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
(ns ai.miniforge.cli.catalog.publication
  "Validate and restore one reviewed tree without executing candidate code."
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [clojure.string :as str]
            [ai.miniforge.cli.catalog.state :as state]
            [ai.miniforge.phase.interface :as phase]
            [ai.miniforge.release-executor.interface :as release]
            [ai.miniforge.redaction.interface :as redaction]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} hook-environment [environment]
  (into {} (remove (fn [[key _]] (or (some #(str/starts-with? key %) ["GH_" "GITHUB_" "ACTIONS_"])
                                     (re-find #"(?i)(TOKEN|KEY|SECRET|PASSWORD|CREDENTIAL)" key)))) environment))

(defn ^{:stratum 0} allowed-path? [config path]
  (and (some #(str/starts-with? path %) (:allowed-path-prefixes config))
       (boolean (re-find #"^(?:(?:components|bases)/[^/]+/(?:src|test|test-resources)/|docs/pull-requests/)" path))
       (not-any? #(str/starts-with? path %) (:blocked-path-prefixes config))
       (not (re-find #"(^|/)(deps|bb)\.edn$" path))
       (not (re-find #"(^|/)\." path))
       (boolean (re-find #"\.(clj|cljc|edn|md)$" path))))

(defn ^{:stratum 0} reviewed? [context]
  (and (phase/succeeded? context)
       (phase/result-succeeded? (get-in context [:execution/phase-results :review :result]))))

(defn ^{:stratum 0} restore-publication-worktree! [source prepared directory]
  (state/execute! source "git" "worktree" "add" "-B" (:branch prepared) directory (:commit-sha prepared))
  (state/execute! directory "git" "submodule" "update" "--init" "standards/miniforge"))

(defn ^{:stratum 0} cleanup-publication! [source directory]
  (process/sh {:dir source} "git" "worktree" "remove" "--force" "--force" directory)
  (when (fs/exists? directory) (fs/delete-tree directory)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} commit-reviewed-tree! [directory baseline prepared]
  (let [tree (state/execute! directory "git" "rev-parse" (str (:commit-sha prepared) "^{tree}"))]
    (state/execute! directory "git" "reset" "--soft" baseline)
    (binding [state/*command-environment* (hook-environment (release/local-git-env))
              process/*defaults* (update process/*defaults* :extra-env hook-environment)]
      (state/execute! directory "git" "-c" "core.hooksPath=.githooks" "commit" "-m"
                      (redaction/redact (get-in prepared [:release-meta :release/commit-message]))))
    (when (= tree (state/execute! directory "git" "rev-parse" "HEAD^{tree}"))
      (assoc prepared :commit-sha (state/execute! directory "git" "rev-parse" "HEAD")))))

(defn ^{:stratum 1} publication-refusal [config changes]
  (let [paths (map second changes)
        document? (some #(and (not= "D" (first %)) (str/starts-with? (second %) "docs/pull-requests/")
                              (str/ends-with? (second %) ".md")) changes)]
    (cond
      (not (every? (partial allowed-path? config) paths)) :protected-publication-path
      (not document?) :missing-committed-pr-document)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} with-checkout! [config record prepared source operation]
  (if-not (and (= (:branch record) (:branch prepared)) (= (:base_branch record) (:base-branch prepared)))
    {:success? false :errors [{:type :publication-ownership-mismatch}]}
    (let [diff (state/execute! source "git" "diff" "--no-renames" "--name-status"
                                (:baseline_commit record) (:commit-sha prepared))
          changes (map #(str/split % #"\t" 2) (str/split-lines diff))]
      (if-let [reason (publication-refusal config changes)]
        {:success? false :errors [{:type reason}]}
        (let [directory (str (fs/create-temp-dir {:prefix "catalog-release-"}))]
          (try
            (restore-publication-worktree! source prepared directory)
            (operation directory prepared)
            (finally (cleanup-publication! source directory))))))))
