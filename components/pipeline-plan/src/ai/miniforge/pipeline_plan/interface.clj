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
(ns ai.miniforge.pipeline-plan.interface
  "Admitted pipeline plans: a versioned, serializable value with stable run
   and stage ids, built from a logical request before anything runs. The
   plan holds data only; binding it to rule functions and connectors is the
   executing side's job."
  (:require
   [ai.miniforge.pipeline-plan.admit :as admit]
   [ai.miniforge.pipeline-plan.checks :as checks]
   [ai.miniforge.pipeline-plan.identity :as identity]
   [ai.miniforge.pipeline-plan.schema :as schema]
   [ai.miniforge.pipeline-plan.wire :as wire]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} AdmittedPlan schema/AdmittedPlan)

(defn ^{:stratum 0} admit
  "Admit `request` given `prior`, the plan admitted earlier under the same
   request key, or nil. Returns the new plan, the prior plan when the
   pipeline, environment and inputs hash the same, a `:conflict` anomaly
   when they do not, or an `:invalid-input` anomaly. The environment is
   hashed, never copied into the plan."
  [request prior]
  (admit/admit request prior))

(defn ^{:stratum 0} plain-value?
  "True when `x` passes the value checks admission applies to a plan:
   plain data of the types EDN reads, that reads back from its canonical
   EDN, with no collection map keys, numbers in their one spelling, no
   keys or set elements mixing a ratio and a decimal or equal numbers of
   two types, and no set whose vectors mix kinds in one position.
   Check a value before comparing its content hash with an admitted one:
   the hash collapses some distinct values, such as 1 and 1.0 in one set."
  [x]
  (checks/plain-plan? x))

(defn ^{:stratum 0} child-stage-id
  "The id of the child named `child-name` that the stage with id `parent-id`
   spawns at run time. The same parent id and name give the same id in any
   process, so a stage whose spawn fn names the same children again gets
   the same child ids; a child's own children derive from its id the same
   way."
  [parent-id child-name]
  (identity/child-stage-id parent-id child-name))

(defn ^{:stratum 0} encode
  "The JSON text of an admitted plan."
  [plan]
  (wire/encode plan))

(defn ^{:stratum 0} decode
  "The admitted plan in JSON text, or an `:invalid-input` anomaly. Decoding
   evaluates no code and resolves no credential."
  [text]
  (wire/decode text))

(comment
  (decode (encode (admit {:request/key      "nightly/2026-12-10"
                          :request/pipeline {:pipeline/name   "P"
                                             :pipeline/stages [{:stage/name "A" :stage/family :ingest}]}}
                         nil))))
