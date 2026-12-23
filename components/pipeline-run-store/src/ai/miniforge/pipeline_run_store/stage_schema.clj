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
(ns ai.miniforge.pipeline-run-store.stage-schema
  "Malli schemas for what the store keeps of one stage of a run: its status
   and each attempt at it."
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} attempt-outcome->stage-status
  "The status a stage has after an attempt that ended with each outcome."
  {:succeeded         :completed
   :transient-failure :failed
   :permanent-failure :failed
   :cancelled         :cancelled})

(def ^{:stratum 0} InstantValue
  [:fn {:error/message "must be a java.time.Instant"} #(instance? Instant %)])

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Attempt
  "One attempt at a stage, recorded before it starts. `:attempt/repeatable?`
   says whether the stage may run again when nobody knows how this attempt
   ended. An attempt with no outcome is running, or its owner died.
   `:attempt/result-hash` is the hash of the file that holds its result."
  [:map {:closed true}
   [:attempt/number pos-int?]
   [:attempt/epoch pos-int?]
   [:attempt/repeatable? :boolean]
   [:attempt/started-at InstantValue]
   [:attempt/ended-at {:optional true} InstantValue]
   [:attempt/result-hash {:optional true} [:re #"^[0-9a-f]{64}$"]]
   [:attempt/outcome {:optional true}
    (into [:enum :interrupted] (keys attempt-outcome->stage-status))]])

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} StageState
  "What became of a stage so far. `:unknown` means that an attempt which
   must not be repeated was interrupted, so nobody knows what it did.
   `:stage/retry-at` is when the owner means to start a pending stage again
   whose last attempt failed. A stage that another stage spawned keeps its definition
   here, since the plan does not have it."
  [:map {:closed true}
   [:stage/name [:string {:min 1}]]
   [:stage/dependencies [:vector :uuid]]
   [:stage/status [:enum :pending :running :completed :failed :cancelled :skipped :unknown]]
   [:stage/attempts [:vector Attempt]]
   [:stage/retry-at {:optional true} InstantValue]
   [:stage/spawned-by {:optional true} :uuid]
   [:stage/definition {:optional true} :map]])

(comment
  (attempt-outcome->stage-status :succeeded))
