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
(ns ai.miniforge.release-executor.publication
  "Publish a frozen, already documented release without a post-push amend."
  (:require [clojure.string :as str]
            [ai.miniforge.release-executor.core :as core]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} documented? [prepared]
  (some #(str/starts-with? % "docs/pull-requests/")
        (keep :path (mapcat :code/files (:code-artifacts prepared)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} publish-committed-release [prepared context]
  (if-not (documented? prepared)
    {:success? false :errors [{:type :missing-committed-pr-document}]}
    (-> (merge (core/release-state {} context {}) prepared)
        core/step-validate-inputs
        core/step-verify-prepared
        core/step-push
        core/step-create-pr
        core/step-update-pr-body
        core/step-build-artifact
        core/step-save-artifact
        core/pipeline->result)))
