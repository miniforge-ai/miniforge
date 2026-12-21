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
(ns ai.miniforge.job-runner.schema
  "What crosses the job runner port: a launch in, and the runner's answers."
  (:require
   [ai.miniforge.job-contract.interface :as contract]
   [malli.util :as mu]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Launch
  "CLOSED. A run to start: its id and workflow, its inputs, and the two
   calls that record its execution state. `claim!` takes no arguments; the
   run goes ahead only when it answers a value that is not nil, false or an
   anomaly. `finish!` takes the outcome."
  [:map {:closed true}
   [:launch/run-id :uuid]
   [:launch/workflow contract/WorkflowRef]
   [:launch/inputs (mu/get contract/SubmitRequest :inputs)]
   [:launch/attempt {:optional true} pos-int?]
   [:launch/recovery-attempt {:optional true} pos-int?]
   [:launch/resources {:optional true} (mu/get contract/SubmitRequest :resources)]
   [:launch/claim! fn?]
   [:launch/finish! fn?]])

(def ^{:stratum 0} Queued [:map {:closed true} [:job-runner/run-id :uuid]])

(def ^{:stratum 0} Stopped
  [:map {:closed true}
   [:job-runner/dropped [:set :uuid]]
   [:job-runner/unfinished [:set :uuid]]])

(comment
  (require '[malli.core :as m])
  (m/validate Stopped {:job-runner/dropped #{} :job-runner/unfinished #{}}))
