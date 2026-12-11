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
(ns ai.miniforge.job-contract.history
  "Records of a run's history on the wire: one event, and a page of
   events after a reader's cursor."
  (:require
   [ai.miniforge.job-contract.messages :as msg]
   [ai.miniforge.job-contract.record :as record]
   [ai.miniforge.job-contract.schema :as schema]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} event-states
  "Every state an event can enter, in any dimension."
  (vec (distinct (mapcat val record/run-states))))

(defn- ^{:stratum 0} entered-in-dimension?
  "True when the state an event enters is a state of its dimension."
  [{:keys [dimension to]}]
  (contains? (set (get record/run-states dimension)) to))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Event
  "One entry of a run's history: the state it entered in one dimension and
   when. A control's events name the control; the one that queues it
   carries its kind and, for a decision kind, the decision. Entering
   `candidate` carries the candidate's hash."
  [:and
   [:map {:closed true}
    [:dimension (apply schema/enum (keys record/run-states))]
    [:to (apply schema/enum event-states)]
    [:at record/Timestamp]
    [:control-id {:optional true} :uuid]
    [:kind {:optional true} schema/ControlKind]
    [:decision {:optional true} schema/Decision]
    [:candidate-hash {:optional true} schema/Sha256Hex]]
   [:fn {:error/message (msg/t :schema/state-outside-dimension)} entered-in-dimension?]])

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} EventsPage
  "Body of `GET /v1/jobs/{run_id}/events`: the events after the cursor
   asked with, oldest first, and the cursor to ask with next. An empty
   page means none are newer, and its cursor is the one asked with."
  [:map {:closed true}
   [:events [:vector Event]]
   [:cursor schema/Cursor]])

(comment
  event-states
  (entered-in-dimension? {:dimension :domain :to :candidate}))
