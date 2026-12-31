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
(ns ai.miniforge.sandbox-lifecycle.interface.runtime-inventory
  "API surface class 1. Check the initial shared-kernel orders placement and limits."
  (:require
   [ai.miniforge.sandbox-lifecycle.interface.applied :as applied]
   [ai.miniforge.sandbox-lifecycle.process-restrictions :as process]
   [ai.miniforge.sandbox-lifecycle.runtime-placement :as placement]
   [malli.core :as m]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} valid?
  (let [plain [:fn #(and (map? %) (not (record? %)) (not (sorted? %)))]
        node [:and :string [:re #"\A[a-z0-9][a-z0-9.-]{0,252}\z"]]]
    (m/validator
     [:tuple
      [:and plain [:map {:closed true} [:node node] [:budget plain]
                   [:profile [:and :string [:re #"\A[a-f0-9]{64}\z"]]]]]
      [:and plain [:map {:closed true} [:target :uuid] [:operation :uuid] [:challenge :uuid]
                   [:cluster-uid :string] [:namespace plain] [:node node] [:pod plain]
                   [:runtime [:vector {:min 3 :max 3} plain]]]]])))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} matches?
  "Supply the approved node, provider profile hash and budget for this challenge.
   The trusted observer must authenticate the capture, bind the runtime
   to that node and decode bounded JSON with unique string keys. Check
   image, storage enforcement, isolation and authority separately."
  [expected capture]
  (try+
    (boolean (and (valid? [expected capture])
                  (applied/matches? (:budget expected) (placement/observation expected capture))))
    (catch IllegalArgumentException _ false)
    (catch ClassCastException _ false)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} processes-match?
  "Require the same authenticated capture as matches?. Check the local
   provider's declared process settings and all three OCI specifications.
   Check image, mounts, kernel enforcement, network policy and current
   authority independently. This observation alone grants no access."
  [expected capture]
  (try+
    (and (matches? expected capture) (process/restricted? capture))
    (catch IllegalArgumentException _ false)
    (catch ClassCastException _ false)))

(comment (processes-match? {} {}))
