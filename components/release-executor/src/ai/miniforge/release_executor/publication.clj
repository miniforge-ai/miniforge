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
  "Publish a frozen prepared commit without a post-push amend."
  (:require [ai.miniforge.release-executor.core :as core]
            [ai.miniforge.release-executor.pipeline :as pipeline]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} publish-committed-release [prepared context]
  (-> (merge (core/release-state {} context {}) prepared)
      core/step-validate-inputs
      core/step-scope-github-token
      core/step-verify-prepared
      core/step-push
      pipeline/step-create-pr
      pipeline/step-update-pr-body
      core/step-build-artifact
      core/step-save-artifact
      core/pipeline->result))
