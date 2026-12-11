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
(ns ai.miniforge.agent-environment-readiness.interface
  "Readiness for agent environments: the checks an environment's requester
   declares, the state a provider observes, and the judge that turns both
   into a verdict. A verdict that is not ready names the reason that decides
   it and that reason's fixed exit code."
  (:require
   [ai.miniforge.agent-environment-readiness.classifier :as classifier]
   [ai.miniforge.agent-environment-readiness.declaration :as declaration]
   [ai.miniforge.agent-environment-readiness.observed :as observed]
   [ai.miniforge.agent-environment-readiness.reasons :as reasons]
   [ai.miniforge.agent-environment-readiness.schema :as schema]
   [ai.miniforge.agent-environment-readiness.validation :as validation]
   [ai.miniforge.agent-environment-readiness.verdict :as verdict]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} contract-version "The contract every declaration names." declaration/contract-version)

(def ^{:stratum 0} Declaration "The checks that must pass, and the timeout for them." declaration/Declaration)

(def ^{:stratum 0} ObservedState "One provider-neutral read of an environment." observed/ObservedState)

(def ^{:stratum 0} architecture-error-marker
  "What a container's status message or log holds when its image was built for another architecture."
  observed/architecture-error-marker)

(def ^{:stratum 0} ClusterDomain "The DNS domain a cluster serves, such as `cluster.local`." schema/ClusterDomain)

(def ^{:stratum 0} Evidence "An observed state, check results, and the command's exit code." verdict/Evidence)

(def ^{:stratum 0} EndpointRef "Where a ready Service is reached, by cluster DNS name." verdict/EndpointRef)

(def ^{:stratum 0} Verdict "Ready, or the reason that decides it and its exit code." verdict/Verdict)

(defn ^{:stratum 0} classify
  "The verdict for `evidence` against `declaration`, or an invalid-input
   anomaly when either fails its schema."
  [declaration evidence]
  (or (validation/failure :anomalies.agent-environment-readiness/invalid-declaration
                          declaration/Declaration declaration)
      (validation/failure :anomalies.agent-environment-readiness/invalid-evidence verdict/Evidence evidence)
      (classifier/classify declaration evidence)))

(defn ^{:stratum 0} reasons
  "Each reason and its exit code, in precedence order."
  []
  @reasons/table)

;------------------------------------------------------------------------------ Rich Comment
(comment
  (map :reason/key (reasons))
  :rcf)
