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
(ns ai.miniforge.cli.catalog.worker
  "Unprivileged implementation: produce a reviewed commit bundle, never publish or write catalog state."
  (:require [babashka.fs :as fs]
            [ai.miniforge.cli.catalog.factory :as factory]
            [ai.miniforge.cli.catalog.proposal :as proposal]
            [ai.miniforge.cli.catalog.publication :as publication]
            [ai.miniforge.cli.catalog.runtime :as runtime]
            [ai.miniforge.cli.catalog.state :as state]
            [ai.miniforge.redaction.interface :as redaction]
            [ai.miniforge.resource-cleanup.interface :as cleanup]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} enqueue! [request-path output-path candidate record]
  (state/atomic-json! request-path {:schema_version 1 :candidate candidate :record record})
  (when output-path (spit output-path "worker_required=true\n" :append true))
  record)

(defn ^{:stratum 0} export! [record output directory prepared]
  (if-let [committed (publication/commit-reviewed-tree! directory (:baseline_commit record) prepared)]
    (do (state/execute! directory "git" "bundle" "create" (str (fs/path output "change.bundle"))
                        "HEAD" (str "^" (:baseline_commit record)))
        {:status "prepared" :prepared committed :factory_review_passed true})
    {:status "failed" :reason "reviewed_tree_changed"}))

(defn ^{:stratum 0} failure [error]
  (when-let [fatal (cleanup/fatal-cause error)] (cleanup/propagate! fatal))
  (binding [*out* *err*] (println (redaction/redact (ex-message error))))
  {:status "failed" :reason "execution_exception"})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} execute-request!
  [config {:keys [source retry-id proposal-sha]} request output]
  (let [{:keys [candidate record]} request
        spec-path (str (fs/create-temp-file {:prefix "catalog-spec-" :suffix ".edn"}))]
    (try
      (state/verify-source! source config)
      (state/execute! source "git" "fetch" "origin" (:baseline_commit record))
      (let [input (proposal/worker-input! config source candidate record retry-id proposal-sha)
            _ (spit spec-path (pr-str (factory/specification config input record)))
            context (factory/execute! config input record source spec-path)
            prepared (get-in context [:execution/phase-results :release :result :output :release/prepared])
            result (if (and prepared (publication/reviewed? context))
                     (publication/with-checkout! config record prepared source (partial export! record output))
                     (select-keys (factory/outcome record context nil (runtime/now)) [:status :reason]))]
        (if (:status result) result
            {:status "failed" :reason (name (get-in result [:errors 0 :type] :factory_failed))}))
      (catch Exception error (failure error))
      (finally (fs/delete-if-exists spec-path)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} execute! [{:keys [opts]}]
  (let [config (state/configuration)
        request (state/checked [:map [:schema_version [:= 1]]
                                [:record [:map [:baseline_commit [:re #"^[a-f0-9]{40}\z"]]]]
                                [:candidate :map]]
                               (state/json-file (:request opts) nil))
        output (str (fs/absolutize (:output opts)))
        _ (fs/create-dirs output)
        result (assoc (execute-request! config opts request output)
                      :schema_version 1 :id (get-in request [:record :id]))]
    (state/atomic-json! (fs/path output "result.json") result)
    (println (pr-str (select-keys result [:id :status :reason])))))
